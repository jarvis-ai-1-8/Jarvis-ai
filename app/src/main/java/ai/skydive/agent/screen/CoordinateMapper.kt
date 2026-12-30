package ai.skydive.agent.screen

import kotlin.math.abs

/**
 * Pure-JVM coordinate converter mapping normalized (0..1000) coordinates,
 * OCR/screenshot boxes, and window-relative offsets to clamped physical display pixels.
 */
object CoordinateMapper {

    const val NORM_MAX = 1000f

    fun clampToDisplay(x: Float, y: Float, displayWidth: Int, displayHeight: Int): Pair<Float, Float> {
        val maxX = maxOf(1f, (displayWidth - 1).toFloat())
        val maxY = maxOf(1f, (displayHeight - 1).toFloat())
        return x.coerceIn(1f, maxX) to y.coerceIn(1f, maxY)
    }

    fun normToDisplay(
        normX: Float,
        normY: Float,
        displayWidth: Int,
        displayHeight: Int
    ): Pair<Float, Float> {
        val w = displayWidth.coerceAtLeast(1).toFloat()
        val h = displayHeight.coerceAtLeast(1).toFloat()
        val x = (normX.coerceIn(0f, NORM_MAX) / NORM_MAX) * w
        val y = (normY.coerceIn(0f, NORM_MAX) / NORM_MAX) * h
        return clampToDisplay(x, y, displayWidth, displayHeight)
    }

    /**
     * Maps a point inside a captured screenshot bitmap back to physical display pixels.
     * Supports full-display screenshots (Android 11-13) and window-scoped captures (Android 14+).
     * Rejects mismatched orientation/aspect ratios rather than tapping the wrong spot.
     */
    fun screenshotPointToDisplay(
        shotX: Float,
        shotY: Float,
        shotWidth: Int,
        shotHeight: Int,
        targetBounds: IntRect,
        displayWidth: Int,
        displayHeight: Int,
        maxAspectDelta: Float = 0.04f
    ): Pair<Float, Float>? {
        if (shotWidth <= 0 || shotHeight <= 0 || !shotX.isFinite() || !shotY.isFinite()) return null
        val tw = if (targetBounds.isValid) targetBounds.width else displayWidth
        val th = if (targetBounds.isValid) targetBounds.height else displayHeight
        if (tw <= 0 || th <= 0) return null
        val shotAspect = shotWidth.toFloat() / shotHeight.toFloat()
        val targetAspect = tw.toFloat() / th.toFloat()
        if (abs(shotAspect - targetAspect) > maxAspectDelta) return null
        val ox = if (targetBounds.isValid) targetBounds.left.toFloat() else 0f
        val oy = if (targetBounds.isValid) targetBounds.top.toFloat() else 0f
        val dx = ox + (shotX / shotWidth.toFloat()).coerceIn(0f, 1f) * tw.toFloat()
        val dy = oy + (shotY / shotHeight.toFloat()).coerceIn(0f, 1f) * th.toFloat()
        return clampToDisplay(dx, dy, displayWidth, displayHeight)
    }

    fun screenshotRectToDisplay(
        rect: IntRect,
        shotWidth: Int,
        shotHeight: Int,
        targetBounds: IntRect,
        displayWidth: Int,
        displayHeight: Int
    ): IntRect? {
        val (l, t) = screenshotPointToDisplay(
            rect.left.toFloat(), rect.top.toFloat(),
            shotWidth, shotHeight, targetBounds, displayWidth, displayHeight
        ) ?: return null
        val (r, b) = screenshotPointToDisplay(
            rect.right.toFloat(), rect.bottom.toFloat(),
            shotWidth, shotHeight, targetBounds, displayWidth, displayHeight
        ) ?: return null
        val out = IntRect(l.toInt(), t.toInt(), maxOf(l.toInt() + 1, r.toInt()), maxOf(t.toInt() + 1, b.toInt()))
        return out.takeIf { it.isValid }
    }

    /** Picks a safe interior tap point strictly inside [bounds] clamped to display dimensions. */
    fun safeTapPoint(bounds: IntRect, displayWidth: Int, displayHeight: Int): Pair<Float, Float>? {
        if (!bounds.isValid) return null
        val x = bounds.centerX
        val y = bounds.centerY
        if (!x.isFinite() || !y.isFinite()) return null
        return clampToDisplay(x, y, displayWidth, displayHeight)
    }
}
