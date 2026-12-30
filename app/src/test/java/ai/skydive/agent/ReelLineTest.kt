package ai.skydive.agent

import android.graphics.Bitmap
import android.graphics.Color
import ai.skydive.agent.automation.ReelProgressLine
import ai.skydive.agent.automation.ReelEndDetector
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReelLineTest {
    @Test fun detectsShortFirstSegmentOfReplayOnlyAfterTrackedMotion() {
        val line = ReelProgressLine()
        val detector = ReelEndDetector()
        val frame = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888)
        fun sample(percent: Int): Boolean {
            frame.eraseColor(Color.BLACK)
            repeat(4 * percent) { frame.setPixel(it, 740, Color.WHITE) }
            return detector.observe(line.read(frame))
        }
        listOf(2, 60, 70, 85, 97, 97).forEach { assertFalse(sample(it)) }
        assertTrue(sample(2))
        assertFalse(sample(2))
        frame.recycle()
    }
}
