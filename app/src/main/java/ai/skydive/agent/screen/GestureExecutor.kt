package ai.skydive.agent.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import ai.skydive.agent.security.SafetyFloorAndTaintGuard
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Physical touch executor reporting distinct GestureStatus states:
 * SUBMITTED -> ACCEPTED -> COMPLETED / CANCELLED / FAILED / BLOCKED.
 */
object GestureExecutor {

    const val DEFAULT_TAP_DURATION_MS = 58L

    fun buildTapPath(x: Float, y: Float): Path = Path().apply {
        moveTo(x, y)
        // Non-degenerate 0.5px stroke so OEM touch dispatchers never discard zero-length taps.
        lineTo(x + 0.5f, y + 0.5f)
    }

    fun tapSync(
        service: AccessibilityService,
        x: Float,
        y: Float,
        durationMs: Long = DEFAULT_TAP_DURATION_MS,
        callbackHandler: Handler
    ): GestureStatus {
        val safeDur = durationMs.coerceIn(45L, 80L)
        SafetyFloorAndTaintGuard.markSelfGestureWindow(safeDur)
        val stroke = GestureDescription.StrokeDescription(buildTapPath(x, y), 0L, safeDur)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        if (Looper.myLooper() == Looper.getMainLooper()) {
            val accepted = runCatching {
                service.dispatchGesture(gesture, null, callbackHandler)
            }.getOrDefault(false)
            return if (accepted) GestureStatus.ACCEPTED else GestureStatus.FAILED
        }

        val latch = CountDownLatch(1)
        val statusRef = AtomicReference(GestureStatus.SUBMITTED)
        val accepted = runCatching {
            service.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        statusRef.set(GestureStatus.COMPLETED)
                        latch.countDown()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        statusRef.set(GestureStatus.CANCELLED)
                        latch.countDown()
                    }
                },
                callbackHandler
            )
        }.getOrDefault(false)

        if (!accepted) return GestureStatus.FAILED
        return try {
            if (latch.await(safeDur + 2_000L, TimeUnit.MILLISECONDS)) statusRef.get() else GestureStatus.ACCEPTED
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            GestureStatus.CANCELLED
        }
    }
}
