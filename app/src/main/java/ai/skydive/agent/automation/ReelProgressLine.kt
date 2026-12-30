package ai.skydive.agent.automation

import android.graphics.Bitmap

/**
 * Local fallback for players which draw their own seek bar. Keep only a row coordinate
 * and a fraction. A still image, scrollbar, spinner, or a cut in the video is not an end.
 */
internal class ReelProgressLine {
    private var row = -1
    private var width = 0
    private var last = -1f
    private var advances = 0
    private var misses = 0
    private var pixels = IntArray(0)

    @Synchronized fun read(frame: Bitmap): Float {
        val w = frame.width
        val h = frame.height
        if (w < 180 || h < 320) return -1f
        if (width != w) {
            row = -1
            last = -1f
            advances = 0
            width = w
            pixels = IntArray(w * 3)
        }
        // Look for a thin, bright white or red horizontal line with contrast on BOTH sides.
        // Probe sparsely across a row. Copy only three rows at a time, never keep the frame.
        val gap = (h / 210).coerceIn(5, 18)
        val step = (w / 300).coerceAtLeast(1)
        val low = h * 70 / 100
        val high = h - gap - 1
        val from = if (row < 0) high else minOf(high, row + 2)
        val to = if (row < 0) low else maxOf(low, row - 2)
        var best = -1
        var bestRow = -1
        // On replay the new line can still be shorter than the normal 6% probe.
        // Only follow a tiny segment on a row already tracked through the final 5%.
        val replay = row >= 0 && advances >= 2 && last >= 95f
        for (y in from downTo to) {
            val probe = frame.getPixel(if (replay) w / 100 else w / 18, y)
            if (!ink(probe)) continue
            frame.getPixels(pixels, 0, w, 0, y, w, 1)
            frame.getPixels(pixels, w, w, 0, y-gap, w, 1)
            frame.getPixels(pixels, 2*w, w, 0, y+gap, w, 1)
            var end = -1
            var hits = 0
            var thin = 0
            var holes = 0
            for (x in 0 until w step step) {
                val p = pixels[x]
                if (!ink(p) || distance(probe,p) > 85) {
                    if (hits > 0 && ++holes >= 3) break
                    if (hits == 0 && x > w / 24) break
                    continue
                }
                holes = 0
                hits++
                if (distance(p, pixels[x+w]) > 70 && distance(p, pixels[x+2*w]) > 70) thin++
                end = x
            }
            if (end > (if (replay) w / 100 else w / 16) && hits * step >= end * 0.90 && thin >= hits * 0.76 && end > best) {
                best = end
                bestRow = y
            }
        }
        if (bestRow < 0) {
            if (++misses >= 3) { row = -1; advances = 0; last = -1f }
            return -1f
        }
        misses = 0
        val value = if (best + step >= w) 100f else 100f * best / w
        if (last >= 0 && value > last && value - last < 35f) advances++
        else if (value < last - 1f && !(last >= 95f && value < 12f)) advances = 0
        row = bestRow
        last = value
        return if (advances >= 2) value else -1f
    }

    private fun ink(c: Int): Boolean {
        val r = c ushr 16 and 255
        val g = c ushr 8 and 255
        val b = c and 255
        return r > 206 && ((g > 206 && b > 206) || (g < 96 && b < 110))
    }
    private fun distance(a: Int,b: Int) = kotlin.math.abs((a ushr 16 and 255)-(b ushr 16 and 255)) +
        kotlin.math.abs((a ushr 8 and 255)-(b ushr 8 and 255)) + kotlin.math.abs((a and 255)-(b and 255))
}
