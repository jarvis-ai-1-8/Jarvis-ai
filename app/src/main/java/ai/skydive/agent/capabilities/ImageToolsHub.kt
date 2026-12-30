package ai.skydive.agent.capabilities

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.agent.MediaAndFileHub
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

data class BackgroundRemovalResult(
    val ok: Boolean,
    val outputPath: String,
    val contentUri: String?,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val detail: String
)

data class OcrTextBlockItem(
    val text: String,
    val leftPx: Int,
    val topPx: Int,
    val rightPx: Int,
    val bottomPx: Int
)

data class OcrExtractionResult(
    val ok: Boolean,
    val text: String,
    val blocks: List<OcrTextBlockItem>,
    val script: String,
    val durationMs: Long,
    val detail: String
)

/**
 * On-device $0 offline Vision & Image Tools powered by Google ML Kit:
 * 1. Subject Segmentation (`removeBackground`) -> saves transparent PNG to `Pictures/Skydive/`.
 * 2. Bilingual Latin + Devanagari OCR (`extractText`, `extractScreenText`) -> reads text from
 *    any photo, screenshot, video frame, or non-accessible canvas screen 100% locally.
 */
object ImageToolsHub {

    private const val MAX_PROCESS_DIM = 2048

    fun extractScreenText(
        context: Context,
        script: String = "auto"
    ): OcrExtractionResult {
        val svc = SkydiveAccessibilityService.instance
            ?: throw IllegalStateException("Turn on Screen Control in Permissions to capture screen text.")
        val shot = svc.captureScreenJpeg(maxWidth = 1080, quality = 85, reuseIfFreshMs = 1500L)
            ?: run {
                val code = svc.lastScreenshotErrorCode
                val reason = if (code != 0) " (error code $code)" else ""
                throw IllegalStateException("Couldn't capture the live screen right now$reason — wait a second and try again.")
            }
        return extractText(context, shot.first.absolutePath, script = script, allowCacheFile = true)
    }

    fun extractText(
        context: Context,
        inputPathOrUri: String,
        script: String = "auto",
        allowCacheFile: Boolean = false
    ): OcrExtractionResult {
        val startedNs = System.nanoTime()
        val trimmed = inputPathOrUri.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("Please pass an image path or content:// URI.")
        }

        val (bitmap, _) = loadBitmap(context, trimmed, allowCacheFile = allowCacheFile)
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        val chosenScript = script.trim().lowercase(Locale.US)

        val blocks = ArrayList<OcrTextBlockItem>()
        val linesOut = ArrayList<String>()

        try {
            val useLatin = chosenScript != "devanagari" && chosenScript != "hi"
            val useDevanagari = chosenScript == "devanagari" || chosenScript == "hi" || chosenScript == "auto"

            if (useLatin) {
                val latinClient = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                try {
                    val res = Tasks.await(latinClient.process(inputImage), 15L, TimeUnit.SECONDS)
                    for (b in res.textBlocks) {
                        val t = b.text.trim()
                        if (t.isNotEmpty()) {
                            val box = b.boundingBox
                            blocks.add(
                                OcrTextBlockItem(
                                    text = t,
                                    leftPx = box?.left ?: 0,
                                    topPx = box?.top ?: 0,
                                    rightPx = box?.right ?: 0,
                                    bottomPx = box?.bottom ?: 0
                                )
                            )
                            linesOut.add(t)
                        }
                    }
                } finally {
                    runCatching { latinClient.close() }
                }
            }

            if (useDevanagari) {
                val devClient = TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
                try {
                    val res = runCatching {
                        Tasks.await(devClient.process(inputImage), 12L, TimeUnit.SECONDS)
                    }.getOrNull()
                    if (res != null) {
                        for (b in res.textBlocks) {
                            val t = b.text.trim()
                            val hasDevanagari = t.any { ch -> ch in '\u0900'..'\u097F' }
                            if (t.isNotEmpty() && (!useLatin || hasDevanagari)) {
                                val box = b.boundingBox
                                blocks.add(
                                    OcrTextBlockItem(
                                        text = t,
                                        leftPx = box?.left ?: 0,
                                        topPx = box?.top ?: 0,
                                        rightPx = box?.right ?: 0,
                                        bottomPx = box?.bottom ?: 0
                                    )
                                )
                                linesOut.add(t)
                            }
                        }
                    }
                } finally {
                    runCatching { devClient.close() }
                }
            }
        } catch (e: Exception) {
            val msg = e.message.orEmpty()
            if (msg.contains("download", ignoreCase = true) || msg.contains("Waiting for the text", ignoreCase = true)) {
                throw IllegalStateException(
                    "The offline OCR model is downloading for first-time use — try again in a few seconds."
                )
            }
            throw IllegalStateException("Couldn't extract text from that image right now.")
        } finally {
            runCatching { bitmap.recycle() }
        }

        val sortedBlocks = blocks
            .distinctBy { "${it.topPx / 16}_${it.text}" }
            .sortedWith(compareBy<OcrTextBlockItem> { it.topPx / 24 }.thenBy { it.leftPx })
        val mergedText = if (sortedBlocks.isNotEmpty()) {
            sortedBlocks.joinToString("\n") { it.text }
        } else {
            linesOut.distinct().joinToString("\n")
        }.trim()

        val durationMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
        val detail = if (mergedText.isEmpty()) {
            "No readable text detected in the image."
        } else {
            "Extracted ${mergedText.length} characters across ${sortedBlocks.size} text blocks."
        }

        return OcrExtractionResult(
            ok = true,
            text = mergedText,
            blocks = sortedBlocks,
            script = chosenScript,
            durationMs = durationMs,
            detail = detail
        )
    }

    fun removeBackground(
        context: Context,
        inputPathOrUri: String,
        outputPath: String? = null
    ): BackgroundRemovalResult {
        val startedNs = System.nanoTime()
        val trimmed = inputPathOrUri.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("Please pass a photo path or content:// URI.")
        }

        val (foreground, baseName) = isolateSubject(context, trimmed)
        return try {
            val finalName = "${File(baseName).name.substringBeforeLast('.')}_nobg.png"
            val (savedPath, savedUri) = saveTransparentPng(context, foreground, finalName, outputPath)
            BackgroundRemovalResult(
                ok = true,
                outputPath = savedPath,
                contentUri = savedUri,
                width = foreground.width,
                height = foreground.height,
                durationMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L),
                detail = "Removed the background and saved '$finalName'."
            )
        } finally {
            foreground.recycle()
        }
    }

    /** Caller owns the preview. No output file is created until the user picks a destination. */
    internal fun previewCutout(context: Context, photo: Uri): Bitmap {
        require(photo.scheme == "content")
        return isolateSubject(context, photo.toString()).first
    }

    private fun isolateSubject(context: Context, input: String): Pair<Bitmap, String> {
        val (source, baseName) = loadBitmap(context, input)
        var foreground: Bitmap? = null
        try {
            val options = SubjectSegmenterOptions.Builder().enableForegroundBitmap().build()
            val segmenter = SubjectSegmentation.getClient(options)
            try {
                val task = segmenter.process(InputImage.fromBitmap(source, 0))
                val result = Tasks.await(task, 25L, TimeUnit.SECONDS)
                val bitmap = result.foregroundBitmap
                    ?: throw IllegalStateException("No clear foreground subject was found.")
                foreground = bitmap
                return bitmap to baseName
            } finally {
                runCatching { segmenter.close() }
            }
        } catch (e: Exception) {
            if (e.message.orEmpty().contains("download", ignoreCase = true) ||
                e.message.orEmpty().contains("waiting for", ignoreCase = true)
            ) {
                throw IllegalStateException("The on-device model is downloading. Try again shortly.", e)
            }
            throw IllegalStateException("Couldn’t separate the subject. Try a clearer photo.", e)
        } finally {
            if (foreground !== source) source.recycle()
        }
    }

    private fun decodeOptions(bounds: BitmapFactory.Options): BitmapFactory.Options {
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Unreadable image." }
        var sample = 1
        val side = maxOf(bounds.outWidth, bounds.outHeight)
        while (side / sample > MAX_PROCESS_DIM) sample *= 2
        return BitmapFactory.Options().apply { inSampleSize = sample }
    }

    private fun loadBitmap(
        context: Context,
        pathOrUri: String,
        allowCacheFile: Boolean = false
    ): Pair<Bitmap, String> {
        val rawBitmap: Bitmap
        val baseName: String

        if (pathOrUri.startsWith("content://")) {
            val uri = Uri.parse(pathOrUri)
            val info = runCatching { MediaAndFileHub.getFileInfo(context, pathOrUri) }.getOrNull()
            baseName = info?.name?.takeIf { it.isNotBlank() } ?: "photo_${System.currentTimeMillis()}"
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, boundsOpts) }
            val decodeOpts = decodeOptions(boundsOpts)
            rawBitmap = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: throw IllegalArgumentException("Couldn't open that photo.")
        } else {
            val cacheCandidate = if (allowCacheFile) File(pathOrUri).canonicalFile else null
            val appCacheRoot = context.applicationContext.cacheDir.canonicalFile
            val file = if (cacheCandidate != null && cacheCandidate.path.startsWith(appCacheRoot.path + File.separator)) {
                cacheCandidate
            } else {
                MediaAndFileHub.resolveConfinedFile(context, pathOrUri)
            }
            if (!file.exists() || !file.isFile) {
                throw IllegalArgumentException("Couldn't find image '${file.name}'.")
            }
            baseName = file.name
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            rawBitmap = BitmapFactory.decodeFile(file.path, decodeOptions(bounds))
                ?: throw IllegalArgumentException("That file doesn't look like a readable image.")
        }

        val maxSide = maxOf(rawBitmap.width, rawBitmap.height)
        if (maxSide <= MAX_PROCESS_DIM) {
            return rawBitmap to baseName
        }
        val scale = MAX_PROCESS_DIM.toFloat() / maxSide.toFloat()
        val scaled = Bitmap.createScaledBitmap(
            rawBitmap,
            (rawBitmap.width * scale).toInt().coerceAtLeast(1),
            (rawBitmap.height * scale).toInt().coerceAtLeast(1),
            true
        )
        rawBitmap.recycle()
        return scaled to baseName
    }

    internal fun writeCutout(context: Context, bitmap: Bitmap, uri: Uri) {
        require(uri.scheme == "content")
        val output = context.contentResolver.openOutputStream(uri, "w")
            ?: throw java.io.IOException("Could not open the destination.")
        output.use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "PNG encoding failed." } }
    }

    private fun atomicPng(bitmap: Bitmap, target: File) {
        val parent = requireNotNull(target.absoluteFile.parentFile)
        parent.mkdirs()
        val temporary = File.createTempFile("cutout-", ".tmp", parent)
        try {
            FileOutputStream(temporary).use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "PNG encoding failed." }
            }
            check(temporary.renameTo(target)) { "Could not save the image." }
        } finally {
            temporary.delete()
        }
    }

    private fun saveTransparentPng(
        context: Context,
        bitmap: Bitmap,
        fileName: String,
        explicitOutputPath: String?
    ): Pair<String, String?> {
        if (!explicitOutputPath.isNullOrBlank()) {
            val target = MediaAndFileHub.resolveConfinedFile(context, explicitOutputPath)
            atomicPng(bitmap, target)
            MediaScannerConnection.scanFile(context.applicationContext, arrayOf(target.path), arrayOf("image/png"), null)
            return target.path to null
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Skydive")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw java.io.IOException("Could not create an image in Pictures.")
            try {
                writeCutout(context, bitmap, uri)
                val doneValues = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                check(resolver.update(uri, doneValues, null, null) > 0) { "Could not publish the image." }
                val friendlyPath = "/storage/emulated/0/Pictures/Skydive/$fileName"
                return friendlyPath to uri.toString()
            } catch (error: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw error
            }
        }

        val picturesDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            "Skydive"
        )
        picturesDir.mkdirs()
        val outFile = File(picturesDir, fileName)
        atomicPng(bitmap, outFile)
        MediaScannerConnection.scanFile(context.applicationContext, arrayOf(outFile.path), arrayOf("image/png"), null)
        return outFile.path to null
    }
}
