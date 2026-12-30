package ai.skydive.agent.holo

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import android.provider.MediaStore
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Dual-Engine Photo -> Hologram Converter:
 * 1) Instant 0 ms local JPEG load for in-HUD Sobel Cyan Wireframe / Stark Scanline shaders
 * 2) Optional Google AI Studio 3D Hologram render (`gemini-3.1-flash-image` -> `gemini-2.5-flash-image`)
 * Recycles temporary decoded bitmaps safely so high-resolution photos never trigger OOM.
 */
class HoloImageEngine(
    private val context: Context,
    private val apiKeyProvider: () -> String
) {
    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        // Transient URI grant only. Never persist the photo or a copy of its contents.
        private val selectedPhoto = MutableStateFlow<Uri?>(null)
        internal val currentPhoto = selectedPhoto.asStateFlow()

        fun clearSelection() { selectedPhoto.value = null }

        fun selectPhoto(uri: Uri) {
            if (uri.scheme == "content" && !uri.authority.isNullOrEmpty()) selectedPhoto.value = uri
        }

        val IMAGE_GEN_MODEL_CHAIN: List<String> = listOf(
            "gemini-3.1-flash-image",
            "gemini-2.5-flash-image"
        )
    }

    @Volatile
    private var lastLoadedUri: Uri? = null
    @Volatile var lastLoadedPhotoBase64: String? = null
        private set

    suspend fun loadUserPhotoAsBase64(customUri: Uri? = null): String? = withContext(Dispatchers.IO) {
        val targetUri = customUri ?: selectedPhoto.value ?: fetchLatestGalleryPhotoUri() ?: return@withContext null
        var original: Bitmap? = null
        var resized: Bitmap? = null
        try {
            val maxDim = 720
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(targetUri)?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
            var sample = 1
            while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > maxDim * 2) sample *= 2
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(targetUri)?.use { input ->
                original = BitmapFactory.decodeStream(input, null, decodeOpts)
            }
            val src = original ?: return@withContext null
            val scale = minOf(1f, maxDim.toFloat() / maxOf(src.width, src.height))
            val targetBmp = if (scale < 1f) {
                resized = Bitmap.createScaledBitmap(
                    src,
                    (src.width * scale).toInt().coerceAtLeast(1),
                    (src.height * scale).toInt().coerceAtLeast(1),
                    true
                )
                resized!!
            } else {
                src
            }
            val out = ByteArrayOutputStream(48 * 1024)
            targetBmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            lastLoadedPhotoBase64 = b64
            lastLoadedUri = targetUri
            b64
        } catch (_: Throwable) {
            null
        } finally {
            if (resized != null && resized !== original) {
                runCatching { resized?.recycle() }
            }
            runCatching { original?.recycle() }
        }
    }

    suspend fun generateAi3dHologramFromLastPhoto(): String? = withContext(Dispatchers.IO) {
        val cleanKey = apiKeyProvider().trim()
        if (cleanKey.isEmpty()) return@withContext null
        // A stale HUD must never upload a previously cleared or replaced selection.
        if (!ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL &&
            (selectedPhoto.value == null || lastLoadedUri != selectedPhoto.value)) return@withContext null
        val sourceB64 = lastLoadedPhotoBase64 ?: loadUserPhotoAsBase64() ?: return@withContext null

        val holoPrompt = "Transform the subject in this photo into an ultra-detailed translucent glowing " +
            "cyan 3D wireframe hologram projection with subtle volumetric blue light beams, geometric HUD schematics, " +
            "and dark-glass holographic contrast, preserving exact facial identity and pose."

        val payload = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", holoPrompt) })
                        add(buildJsonObject {
                            put("inlineData", buildJsonObject {
                                put("mimeType", "image/jpeg")
                                put("data", sourceB64)
                            })
                        })
                    })
                })
            })
            put("generationConfig", buildJsonObject {
                put("responseModalities", buildJsonArray {
                    add(JsonPrimitive("TEXT"))
                    add(JsonPrimitive("IMAGE"))
                })
            })
        }.toString()

        for (model in ai.skydive.agent.brain.GeminiModelDiscovery.imageModels(cleanKey).take(3)) {
            val urlStr = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
            val generated = runCatching {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 10_000
                    readTimeout = 45_000
                    setRequestProperty("x-goog-api-key", cleanKey)
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
                conn.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
                val code = conn.responseCode
                if (code !in 200..299) {
                    ai.skydive.agent.brain.GeminiModelDiscovery.httpError(code,model)
                    conn.disconnect()
                    return@runCatching null
                }
                val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                conn.disconnect()

                val root = json.parseToJsonElement(body).jsonObject
                val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("content")?.jsonObject
                    ?.get("parts")?.jsonArray ?: return@runCatching null

                for (el in parts) {
                    val inline = el.jsonObject["inlineData"]?.jsonObject ?: continue
                    val mime = inline["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val data = inline["data"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (mime.startsWith("image/") && data.isNotEmpty()) {
                        return@runCatching "data:$mime;base64,$data"
                    }
                }
                null
            }.getOrNull()
            if (generated != null) return@withContext generated
        }
        null
    }

    private fun fetchLatestGalleryPhotoUri(): Uri? {
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"
        return runCatching {
            context.contentResolver.query(collection, projection, null, null, sortOrder)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    ContentUris.withAppendedId(collection, cursor.getLong(0))
                } else null
            }
        }.getOrNull()
    }
}
