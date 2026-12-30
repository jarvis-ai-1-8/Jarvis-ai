package ai.skydive.agent.automation

import android.content.Context
import android.content.Intent
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Optional Zero-Accessibility Device Control Engine via Local Wireless ADB (`/adb_ui` on AntiGem).
 *
 * When a phone ROM emits chimes whenever ANY AccessibilityService is enabled in Android Settings,
 * users can turn Accessibility completely OFF and route taps, swipes, text input, and screen dumps
 * silently through local Wireless ADB (`127.0.0.1:8765/adb_ui`). Falls back automatically to
 * [SkydiveAccessibilityService] when the ADB bridge isn't running.
 */
class ZeroAccessibilityAdbController(
    private val context: Context,
    private val loopBaseUrl: String = "http://127.0.0.1:8765"
) {
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun callAdb(payload: JsonObject): JsonObject? = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL("$loopBaseUrl/adb_ui").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 2_000
                readTimeout = 8_000
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(StandardCharsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return@runCatching null
            }
            val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            conn.disconnect()
            json.parseToJsonElement(body).jsonObject
        }.getOrNull()
    }

    suspend fun openAppAndScan(appQuery: String): JsonObject {
        val pm = context.packageManager
        val clean = appQuery.trim().lowercase(Locale.US)
        val mainIntent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
        val match = runCatching {
            pm.queryIntentActivities(mainIntent, 0).firstOrNull {
                val lbl = it.loadLabel(pm).toString().lowercase(Locale.US)
                val pkg = it.activityInfo.packageName.lowercase(Locale.US)
                lbl == clean || lbl.contains(clean) || pkg.contains(clean)
            }
        }.getOrNull() ?: return buildJsonObject { put("ok", false); put("status", "app_not_found") }

        pm.getLaunchIntentForPackage(match.activityInfo.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            runCatching { context.startActivity(this) }
        }
        delay(550L)
        return readScreen()
    }

    suspend fun readScreen(): JsonObject {
        val adbDump = callAdb(buildJsonObject { put("action", "dump_screen") })
        if (adbDump != null && adbDump["status"]?.jsonPrimitive?.contentOrNull == "ok") {
            return adbDump
        }
        return SkydiveAccessibilityService.instance?.captureFastScreenDigest(30)
            ?: buildJsonObject { put("ok", false); put("status", "no_control_backend") }
    }

    suspend fun tap(x: Int, y: Int): JsonObject? =
        callAdb(buildJsonObject { put("action", "tap"); put("x", x); put("y", y) })

    suspend fun typeText(text: String): JsonObject? =
        callAdb(buildJsonObject { put("action", "text"); put("text", text) })

    suspend fun clickFeedItemOrText(feedIndex: Int? = null, targetText: String? = null): JsonObject {
        val dump = callAdb(buildJsonObject { put("action", "dump_screen") })
        val items: JsonArray? = dump?.get("items")?.jsonArray
        if (items != null) {
            val screenH = context.resources.displayMetrics.heightPixels.coerceAtLeast(1)
            var chosen: JsonObject? = null
            if (feedIndex != null) {
                val feedCandidates = items.mapNotNull { el ->
                    val obj = el.jsonObject
                    val cy = obj["cy"]?.jsonPrimitive?.intOrNull ?: 0
                    val txt = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val rid = obj["res_id"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase(Locale.US)
                    if (cy > screenH * 0.15f && cy < screenH * 0.90f && !rid.contains("search") && txt.length > 8) obj else null
                }
                chosen = feedCandidates.getOrNull(feedIndex)
            } else if (!targetText.isNullOrBlank()) {
                val needle = targetText.lowercase(Locale.US)
                chosen = items.firstOrNull { el ->
                    el.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase(Locale.US).contains(needle)
                }?.jsonObject
            }
            if (chosen != null) {
                val cx = chosen["cx"]?.jsonPrimitive?.intOrNull ?: 0
                val cy = chosen["cy"]?.jsonPrimitive?.intOrNull ?: 0
                tap(cx, cy)
                return buildJsonObject {
                    put("ok", true)
                    put("status", "tapped_via_adb")
                    put("matched", chosen["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                }
            }
        }
        return buildJsonObject { put("ok", false); put("status", "adb_target_not_found") }
    }

    suspend fun swipeUpNextReel(): JsonObject {
        val dm = context.resources.displayMetrics
        val cx = dm.widthPixels / 2
        return callAdb(buildJsonObject {
            put("action", "swipe")
            put("x1", cx)
            put("y1", (dm.heightPixels * 0.82f).toInt())
            put("x2", cx)
            put("y2", (dm.heightPixels * 0.18f).toInt())
            put("duration_ms", 150)
        }) ?: buildJsonObject { put("ok", false); put("status", "adb_unavailable") }
    }
}
