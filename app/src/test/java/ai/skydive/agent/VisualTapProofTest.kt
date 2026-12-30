package ai.skydive.agent

import ai.skydive.agent.accessibility.VisualTapProof
import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class VisualTapProofTest {
    @Test fun rejectsChangedPixelsAndInvalidCoordinates() {
        fun proof(color:Int):VisualTapProof {
            val bitmap=Bitmap.createBitmap(400,800,Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(color)
            val output=ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG,100,output)
            bitmap.recycle()
            return requireNotNull(VisualTapProof.from(output.toByteArray()))
        }
        val first=proof(Color.BLUE)
        assertTrue(first.agrees(proof(Color.BLUE),.5f,.5f))
        assertFalse(first.agrees(proof(Color.RED),.5f,.5f))
        assertFalse(first.agrees(first,Float.NaN,.5f))
        assertFalse(first.agrees(first,1f,.5f))
    }
}
