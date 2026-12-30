package ai.skydive.agent.screen

import android.graphics.BitmapFactory
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.accessibility.VisualTapProof
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit

/**
 * Level-3 authorized on-device OCR target resolver (Latin + Devanagari via ML Kit).
 * Maps screenshot bounding boxes to exact physical display pixels via [CoordinateMapper]
 * and validates target stability with [VisualTapProof] before permitting a physical tap.
 */
object VisualTargetResolver {

    data class OcrTarget(
        val text: String,
        val displayX: Float,
        val displayY: Float,
        val displayBounds: IntRect,
        val score: Int
    )

    fun findTextTarget(
        service: SkydiveAccessibilityService,
        snapshot: ScreenSnapshot,
        query: String,
        phoneSuffix: Boolean = false,
        channelTitle: Boolean = false,
        stillValid: () -> Boolean
    ): OcrTarget? {
        if (snapshot.isProtected || snapshot.hasPasswordFocused || !stillValid()) return null
        val firstShot = service.captureScreenJpeg(maxWidth = 1080, quality = 84, reuseIfFreshMs = 0L) ?: return null
        val bytes1 = runCatching { firstShot.first.readBytes() }.getOrNull() ?: return null
        val proof1 = VisualTapProof.from(bytes1) ?: return null
        val bmp = BitmapFactory.decodeByteArray(bytes1, 0, bytes1.size) ?: return null
        val bw = bmp.width
        val bh = bmp.height
        val useDevanagari = query.any { it in '\u0900'..'\u097F' }
        val recognizer = TextRecognition.getClient(
            if (useDevanagari) DevanagariTextRecognizerOptions.Builder().build()
            else TextRecognizerOptions.DEFAULT_OPTIONS
        )
        val lines = try {
            val image = InputImage.fromBitmap(bmp, 0)
            val task = recognizer.process(image)
            task.addOnCompleteListener {
                recognizer.close()
                bmp.recycle()
            }
            Tasks.await(task, 1_800L, TimeUnit.MILLISECONDS).textBlocks.flatMap { it.lines }
        } catch (_: Exception) {
            return null
        }

        val targetAlias = ScreenTargetResolver.canonicalAlias(query) ?: ScreenTargetResolver.normalizeNavLabel(query)
        val qNorm = ScreenTargetResolver.normalizeNavLabel(query)
        val hits = lines.mapNotNull { line ->
            val box = line.boundingBox ?: return@mapNotNull null
            val norm = ScreenTargetResolver.normalizeNavLabel(line.text)
            val alias = ScreenTargetResolver.canonicalAlias(line.text)
            val score = when {
                channelTitle -> ai.skydive.agent.automation.VisibleVoiceTap.rank(line.text,query,true)
                phoneSuffix -> {
                    val number=ai.skydive.agent.automation.WhatsAppSuffix.digits(line.text)
                    if (number?.endsWith(query)==true && box.top>bh*.08f && box.bottom<bh*.95f &&
                        box.left in (bw*.08f).toInt()..(bw*.42f).toInt()) 95 else 0
                }
                norm == qNorm -> 90
                alias != null && alias == targetAlias -> 86
                else -> 0
            }
            if (score == 0) return@mapNotNull null
            val mappedRect = CoordinateMapper.screenshotRectToDisplay(
                IntRect(box.left, box.top, box.right, box.bottom),
                bw, bh,
                snapshot.windowBounds,
                snapshot.screenWidth,
                snapshot.screenHeight
            ) ?: return@mapNotNull null
            OcrTarget(line.text.trim(), mappedRect.centerX, mappedRect.centerY, mappedRect, score)
        }
        val chosen = if(channelTitle) hits.filter { it.score==hits.maxOf { h -> h.score } }.singleOrNull() ?: return null else hits.singleOrNull() ?: return null
        if (!stillValid()) return null

        // Verify target did not shift before committing a coordinate gesture.
        val secondShot = service.captureScreenJpeg(maxWidth = 1080, quality = 84, reuseIfFreshMs = 0L) ?: return null
        val bytes2 = runCatching { secondShot.first.readBytes() }.getOrNull() ?: return null
        val proof2 = VisualTapProof.from(bytes2) ?: return null
        val nx = (chosen.displayX / snapshot.screenWidth.coerceAtLeast(1).toFloat()).coerceIn(0f, 0.9999f)
        val ny = (chosen.displayY / snapshot.screenHeight.coerceAtLeast(1).toFloat()).coerceIn(0f, 0.9999f)
        return if (proof1.agrees(proof2, nx, ny)) chosen else null
    }
}
