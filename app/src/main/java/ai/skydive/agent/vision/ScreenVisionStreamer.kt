package ai.skydive.agent.vision

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dual-Mode Live Screen Vision Streamer (1080p JPEG @ quality 82):
 *
 * 1) **MediaProjection Mode** (when user grants live projection):
 *    Captures 600 ms frames via `VirtualDisplay` + `ImageReader`, cleanly crops row-padding
 *    artifacts so no black right-edge border ever leaks, and recycles every bitmap immediately.
 * 2) **Zero-Popup Accessibility Mode** (automatic fallback on Android 11+):
 *    Uses [SkydiveAccessibilityService.captureScreenJpeg] respecting the OS ~1.1 s screenshot
 *    cooldown — ZERO extra MediaProjection consent dialog every call!
 *
 * Deduplicates static unchanged screens via SHA-1 hash so WebSocket bandwidth stays lean
 * while still supporting forced immediate captures (`captureNow(force = true)`).
 */
class ScreenVisionStreamer(
    private val mediaProjection: MediaProjection? = null,
    private val screenWidth: Int = 1080,
    private val screenHeight: Int = 1920,
    private val jpegQuality: Int = 82,
    private val canCapture: () -> Boolean = { true },
    private val onFrameCaptured: (jpegBytes: ByteArray) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val running = AtomicBoolean(false)

    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var streamJob: Job? = null

    @Volatile
    private var lastFrameHash: String = ""

    @Volatile
    private var latestFrameBytes: ByteArray? = null

    fun isRunning(): Boolean = running.get()

    fun latestFrame(): ByteArray? = latestFrameBytes

    fun hasVisionSource(): Boolean =
        mediaProjection != null ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && SkydiveAccessibilityService.instance != null)

    fun startStreaming(intervalMs: Long? = null) {
        if (!running.compareAndSet(false, true)) return
        lastFrameHash = ""

        val proj = mediaProjection
        if (proj != null) {
            startMediaProjectionLoop(proj, intervalMs ?: 200L)
        } else {
            startAccessibilityLoop(intervalMs ?: 350L)
        }
    }

    private var projectionCallback: MediaProjection.Callback? = null

    private fun startMediaProjectionLoop(proj: MediaProjection, intervalMs: Long) {
        // Android 14+ (API 34-36) mandates registerCallback() BEFORE createVirtualDisplay()
        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                stopStreaming()
            }
        }
        projectionCallback = cb
        runCatching { proj.registerCallback(cb, android.os.Handler(android.os.Looper.getMainLooper())) }

        val reader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        virtualDisplay = runCatching {
            proj.createVirtualDisplay(
                "JarvisScreenStream",
                screenWidth,
                screenHeight,
                160,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                null
            )
        }.getOrNull()

        if (virtualDisplay == null) {
            running.set(false)
            runCatching { reader.close() }
            imageReader = null
            return
        }

        streamJob = scope.launch {
            while (isActive && running.get()) {
                delay(intervalMs.coerceAtLeast(180L))
                if (!canCapture()) continue
                val jpeg = grabMediaProjectionFrame() ?: continue
                emitIfChanged(jpeg, force = false)
            }
        }
    }

    private fun startAccessibilityLoop(intervalMs: Long) {
        streamJob = scope.launch {
            // Brief settle delay so the WebSocket call greeting starts instantly
            delay(180L)
            while (isActive && running.get()) {
                if (!canCapture()) { delay(250L); continue }
                val svc = SkydiveAccessibilityService.instance
                if (svc != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val shot = runCatching {
                        svc.captureScreenJpeg(
                            maxWidth = screenWidth,
                            quality = jpegQuality,
                            reuseIfFreshMs = 180L, waitForSlot = false
                        )?.first
                    }.getOrNull()
                    if (shot != null && shot.isFile && shot.length() > 256L) {
                        val bytes = runCatching { shot.readBytes() }.getOrNull()
                        if (bytes != null && bytes.isNotEmpty()) {
                            emitIfChanged(bytes, force = false)
                        }
                    }
                }
                delay(intervalMs.coerceAtLeast(300L))
            }
        }
    }

    /**
     * Immediately captures and emits a fresh screen JPEG frame (e.g. right after opening YouTube
     * or when the user asks "screen pe kya chal raha hai?").
     */
    fun captureNow(force: Boolean = true): ByteArray? {
        val bytes = if (mediaProjection != null) {
            grabMediaProjectionFrame()
        } else {
            val svc = SkydiveAccessibilityService.instance ?: return null
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
            val shot = runCatching {
                svc.captureScreenJpeg(
                    maxWidth = screenWidth,
                    quality = jpegQuality,
                    reuseIfFreshMs = if (force) 0L else 450L
                )?.first
            }.getOrNull()
            if (shot != null && shot.isFile && shot.length() > 256L) {
                runCatching { shot.readBytes() }.getOrNull()
            } else null
        }
        if (bytes != null && bytes.isNotEmpty()) {
            emitIfChanged(bytes, force = force)
        }
        return bytes
    }

    private fun grabMediaProjectionFrame(): ByteArray? {
        val image = runCatching { imageReader?.acquireLatestImage() }.getOrNull() ?: return null
        var rawBitmap: Bitmap? = null
        var croppedBitmap: Bitmap? = null
        return try {
            val plane = image.planes.firstOrNull() ?: return null
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            if (pixelStride <= 0) return null
            val rowPadding = (rowStride - pixelStride * screenWidth).coerceAtLeast(0)
            val paddedWidth = screenWidth + rowPadding / pixelStride

            rawBitmap = Bitmap.createBitmap(paddedWidth, screenHeight, Bitmap.Config.ARGB_8888)
            rawBitmap.copyPixelsFromBuffer(buffer)

            // Crop out row-stride padding so Gemini never sees distorted right-edge bands
            val finalBmp = if (paddedWidth > screenWidth) {
                croppedBitmap = Bitmap.createBitmap(rawBitmap, 0, 0, screenWidth, screenHeight)
                croppedBitmap
            } else {
                rawBitmap
            }
            val out = ByteArrayOutputStream(32 * 1024)
            finalBmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(35, 90), out)
            out.toByteArray()
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { image.close() }
            if (croppedBitmap != null && croppedBitmap !== rawBitmap) {
                runCatching { croppedBitmap.recycle() }
            }
            runCatching { rawBitmap?.recycle() }
        }
    }

    private fun emitIfChanged(jpegBytes: ByteArray, force: Boolean) {
        val hash = sha1Short(jpegBytes)
        latestFrameBytes = jpegBytes
        if (!force && hash == lastFrameHash) return
        lastFrameHash = hash
        onFrameCaptured(jpegBytes)
    }

    private fun sha1Short(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes).take(8).joinToString("") { "%02x".format(it) }

    fun stopStreaming() {
        running.set(false)
        streamJob?.cancel()
        streamJob = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        projectionCallback?.let { cb -> runCatching { mediaProjection?.unregisterCallback(cb) } }
        projectionCallback = null
    }

    fun release() {
        stopStreaming()
        runCatching { scope.cancel() }
    }
}
