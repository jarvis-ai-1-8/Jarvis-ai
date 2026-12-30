package ai.skydive.agent.screen

import ai.skydive.agent.service.McpState
import ai.skydive.agent.service.OverlayHighlight

/**
 * Single pointer coordinator ensuring the visual cursor arrow tracks the exact
 * physical target coordinate and NEVER displays a press ripple before execution succeeds.
 */
object PointerController {

    fun moveToTarget(xPx: Float, yPx: Float, label: String, travelMs: Long = 48L) {
        McpState.notifyCursorPoint(
            xPx = xPx,
            yPx = yPx,
            press = false,
            travelMs = travelMs.coerceIn(32L, 85L),
            label = label.trim().take(24)
        )
    }

    fun confirmPressRipple(xPx: Float, yPx: Float, bounds: IntRect, label: String, hideOverlayRippleWhenCursorAttached: Boolean) {
        val clean = label.trim().take(24)
        McpState.notifyCursorPoint(
            xPx = xPx,
            yPx = yPx,
            press = true,
            travelMs = 38L,
            label = clean
        )
        if (!hideOverlayRippleWhenCursorAttached) {
            McpState.setHighlight(
                OverlayHighlight(
                    leftPx = bounds.left.toFloat().coerceAtLeast(1f),
                    topPx = bounds.top.toFloat().coerceAtLeast(1f),
                    rightPx = bounds.right.toFloat().coerceAtLeast(2f),
                    bottomPx = bounds.bottom.toFloat().coerceAtLeast(2f),
                    label = clean,
                    pointerX = xPx,
                    pointerY = yPx,
                    kind = "ripple",
                    autoExpireMs = 170L
                )
            )
        }
    }

    fun clear() {
        McpState.clearCursor()
    }
}
