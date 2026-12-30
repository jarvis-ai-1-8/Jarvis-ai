package ai.skydive.agent.ui

import android.graphics.PathMeasure
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.sin

private data class NeuralNodeSpec(
    val label: String,
    val icon: ImageVector,
    val isLeft: Boolean,
    val rowIndex: Int // 0 = top, 1 = mid, 2 = bottom
)

private val NEURAL_NODES = listOf(
    NeuralNodeSpec("Screen", Icons.Rounded.Smartphone, isLeft = true, rowIndex = 0),
    NeuralNodeSpec("Vision", Icons.Rounded.Visibility, isLeft = true, rowIndex = 1),
    NeuralNodeSpec("Web", Icons.Rounded.Public, isLeft = true, rowIndex = 2),
    NeuralNodeSpec("Voice", Icons.Rounded.GraphicEq, isLeft = false, rowIndex = 0),
    NeuralNodeSpec("Local AI", Icons.Rounded.Memory, isLeft = false, rowIndex = 1),
    NeuralNodeSpec("Memory", Icons.Rounded.AutoAwesome, isLeft = false, rowIndex = 2)
)

private val THINKING_STAGES = listOf("Thinking…")

@Composable
fun rememberThinkingStageCaption(active: Boolean = true): String = "Thinking…"

/**
 * Radial Neural Hub "Thinking" Animation inspired by the user's radial brain-hub reference:
 * - Soft concentric pulsing rings radiating from the glowing central AI Brain core
 * - 6 smooth curved Bezier branches linking 6 sleek rounded tool nodes (`Screen`, `Vision`,
 *   `Web` on the left; `Voice`, `Local AI`, `Memory` on the right)
 * - Luminous energy packets gliding seamlessly inward/outward along each branch while thinking.
 */
@Composable
fun NeuralThinkingHubCard(
    modifier: Modifier = Modifier,
    caption: String? = null
) {
    val transition = rememberInfiniteTransition(label = "neural_hub")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "neural_pulse"
    )
    val dark = isSystemInDarkTheme()
    val resolvedCaption = caption ?: rememberThinkingStageCaption(active = true)

    Box(
        modifier = modifier
            .fillMaxWidth(0.94f)
            .background(Color.Transparent),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            NeuralHubDiagram(
                pulse = pulse,
                dark = dark,
                height = 132.dp,
                showNodeIcons = true
            )
            AnimatedContent(
                targetState = resolvedCaption,
                transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(180)) },
                label = "thinking_caption_fade"
            ) { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (dark) Color(0xFFE2E8F0) else Color(0xFF1E293B)
                )
            }
        }
    }
}

/**
 * Ambient radial ring + Bezier neural pulse aura drawn behind the living Jarvis robot
 * on the Assistant tab whenever `orbState == VoiceOrbState.THINKING`.
 */
@Composable
fun NeuralThinkingAuraOverlay(
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "neural_aura")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "aura_pulse"
    )
    val dark = isSystemInDarkTheme()
    NeuralHubDiagram(
        pulse = pulse,
        dark = dark,
        height = 260.dp,
        showNodeIcons = false,
        modifier = modifier
    )
}

@Composable
private fun NeuralHubDiagram(
    pulse: Float,
    dark: Boolean,
    height: Dp,
    showNodeIcons: Boolean,
    modifier: Modifier = Modifier
) {
    val composePath = remember { Path() }
    val pathMeasure = remember { PathMeasure() }
    val posArr = remember { FloatArray(2) }
    val ringTint = if (dark) Color(0xFF8B5CF6) else Color(0xFF64748B)
    val accentCyan = Color(0xFF38BDF8)
    val accentViolet = Color(0xFFA78BFA)
    val wireColor = if (dark) Color.White.copy(alpha = 0.24f) else Color(0xFF334155).copy(alpha = 0.36f)
    val tileFill = if (dark) Color.White.copy(alpha = 0.14f) else Color(0xFF0F172A).copy(alpha = 0.08f)
    val tileRim = if (dark) Color.White.copy(alpha = 0.34f) else Color(0xFF0F172A).copy(alpha = 0.24f)
    val nodeIconTint = if (dark) Color.White else Color(0xFF0F172A)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val maxR = minOf(size.width * 0.25f, size.height * 0.46f)

            // 1. Soft concentric pulsing halo rings (radial brain hub aesthetic!)
            for (i in 0..3) {
                val baseFrac = 0.42f + i * 0.20f
                val breathe = 0.04f * sin((pulse * 2f * Math.PI + i * 0.9f)).toFloat()
                val r = maxR * (baseFrac + breathe)
                val alpha = ((0.20f - i * 0.042f) + 0.04f * (1f - i / 3f)).coerceIn(0.03f, 0.28f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            if (i == 0) accentViolet.copy(alpha = alpha * 1.4f) else ringTint.copy(alpha = alpha),
                            if (i == 3) accentCyan.copy(alpha = alpha * 0.9f) else ringTint.copy(alpha = alpha * 0.55f)
                        ),
                        center = Offset(cx, cy),
                        radius = r
                    ),
                    radius = r,
                    center = Offset(cx, cy)
                )
            }

            // Orbiting dual neural arcs when rendered behind the living Jarvis robot
            if (!showNodeIcons) {
                val orbitR = maxR * 0.88f
                val arcRect = Size(orbitR * 2f, orbitR * 2f)
                val topLeft = Offset(cx - orbitR, cy - orbitR)
                val sweepBase = pulse * 360f
                drawArc(
                    color = accentViolet.copy(alpha = 0.58f),
                    startAngle = sweepBase,
                    sweepAngle = 82f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcRect,
                    style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
                )
                drawArc(
                    color = accentCyan.copy(alpha = 0.52f),
                    startAngle = (sweepBase + 180f) % 360f,
                    sweepAngle = 70f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcRect,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // 2. 6 curved Bezier neural branches + traveling glowing energy orbs
            val leftX = size.width * 0.10f
            val rightX = size.width * 0.90f
            val rowYs = floatArrayOf(size.height * 0.18f, size.height * 0.50f, size.height * 0.82f)
            val tileSize = if (showNodeIcons) 30.dp.toPx() else 12.dp.toPx()

            NEURAL_NODES.forEachIndexed { idx, spec ->
                val targetX = if (spec.isLeft) leftX else rightX
                val targetY = rowYs[spec.rowIndex]
                val ctrl1X = if (spec.isLeft) cx - (cx - leftX) * 0.55f else cx + (rightX - cx) * 0.55f
                val ctrl2X = targetX
                val ctrl2Y = if (spec.rowIndex == 1) cy else cy + (targetY - cy) * 0.22f

                composePath.reset()
                composePath.moveTo(cx, cy)
                composePath.cubicTo(ctrl1X, cy, ctrl2X, ctrl2Y, targetX, targetY)
                drawPath(
                    path = composePath,
                    color = wireColor,
                    style = Stroke(width = 1.3.dp.toPx(), cap = StrokeCap.Round)
                )

                // Traveling glowing pulse packet along exact Bezier curve (zero per-frame PathMeasure alloc!)
                pathMeasure.setPath(composePath.asAndroidPath(), false)
                val len = pathMeasure.length
                if (len > 1f) {
                    val t = (pulse + idx * 0.167f) % 1f
                    // Alternate inbound/outbound pulses for alive neural flow
                    val dist = if (idx % 2 == 0) t * len else (1f - t) * len
                    pathMeasure.getPosTan(dist, posArr, null)
                    val orbCol = if (idx % 2 == 0) accentCyan else accentViolet
                    drawCircle(color = orbCol.copy(alpha = 0.28f), radius = 6.dp.toPx(), center = Offset(posArr[0], posArr[1]))
                    drawCircle(color = orbCol.copy(alpha = 0.92f), radius = 2.6.dp.toPx(), center = Offset(posArr[0], posArr[1]))
                }

                // Rounded glass node tile anchor
                val half = tileSize * 0.5f
                val wave = (pulse + idx * 0.167f) % 1f
                val glowWave = if (wave > 0.72f) (wave - 0.72f) / 0.28f else 0f

                if (glowWave > 0f) {
                    drawRoundRect(
                        color = (if (idx % 2 == 0) accentCyan else accentViolet).copy(alpha = 0.28f * glowWave),
                        topLeft = Offset(targetX - half - 3.dp.toPx(), targetY - half - 3.dp.toPx()),
                        size = Size(tileSize + 6.dp.toPx(), tileSize + 6.dp.toPx()),
                        cornerRadius = CornerRadius(11.dp.toPx(), 11.dp.toPx())
                    )
                }
                drawRoundRect(
                    color = tileFill,
                    topLeft = Offset(targetX - half, targetY - half),
                    size = Size(tileSize, tileSize),
                    cornerRadius = CornerRadius(9.dp.toPx(), 9.dp.toPx())
                )
                drawRoundRect(
                    color = if (glowWave > 0.2f) accentCyan.copy(alpha = 0.65f) else tileRim,
                    topLeft = Offset(targetX - half, targetY - half),
                    size = Size(tileSize, tileSize),
                    cornerRadius = CornerRadius(9.dp.toPx(), 9.dp.toPx()),
                    style = Stroke(width = 1.dp.toPx())
                )
            }
        }

        // Overlay crisp node icons + center glowing Brain core (Chat bubble card mode)
        if (showNodeIcons) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .padding(start = 10.dp)
                        .height(height),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    NEURAL_NODES.filter { it.isLeft }.forEach { spec ->
                        Box(
                            modifier = Modifier
                                .padding(vertical = 8.dp)
                                .size(30.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = spec.icon,
                                contentDescription = spec.label,
                                tint = nodeIconTint,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
                // Center luminous brain core pill
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(
                            brush = Brush.radialGradient(
                                listOf(
                                    Color(0xFFFDA4AF).copy(alpha = 0.92f),
                                    Color(0xFFEC4899).copy(alpha = 0.72f),
                                    Color(0xFF8B5CF6).copy(alpha = 0.25f)
                                )
                            ),
                            shape = RoundedCornerShape(999.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Psychology,
                        contentDescription = "JARVIS AI Brain",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Column(
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .height(height),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    NEURAL_NODES.filter { !it.isLeft }.forEach { spec ->
                        Box(
                            modifier = Modifier
                                .padding(vertical = 8.dp)
                                .size(30.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = spec.icon,
                                contentDescription = spec.label,
                                tint = nodeIconTint,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
