package ai.skydive.agent.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.skydive.agent.ui.theme.SpaceMonoLabelFamily
import ai.skydive.agent.ui.theme.pressBounce
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

val StudioPrismColors = listOf(
    Color(0xFF00E5FF),
    Color(0xFF3B82F6),
    Color(0xFF9333EA),
    Color(0xFFFFAB00),
    Color(0xFF00E5FF)
)

@Composable
fun LiquidAuroraStudioBackdrop(
    modifier: Modifier = Modifier,
    darkMode: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.45f,
    content: @Composable BoxScope.() -> Unit
) {
    val baseBg = if (darkMode) Color(0xFF080F19) else Color(0xFFF5F5F7)
    val orbA = if (darkMode) Color(0xFF266693).copy(alpha = 0.22f) else Color(0xFFDCE8FA).copy(alpha = 0.90f)
    val orbB = if (darkMode) Color(0xFF167079).copy(alpha = 0.16f) else Color(0xFFE1F2F2).copy(alpha = 0.85f)
    val orbC = if (darkMode) Color(0xFF06B6D4).copy(alpha = 0.12f) else Color(0xFFE0F2FE).copy(alpha = 0.55f)
    val gridLine = if (darkMode) Color.White.copy(alpha = 0.012f) else Color(0xFF0F172A).copy(alpha = 0.010f)
    val centerLift = if (darkMode) Color(0xFF111827).copy(alpha = 0.35f) else Color.White.copy(alpha = 0.65f)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(baseBg)
            .drawWithCache {
                val w = size.width
                val h = size.height
                val liftBrush = Brush.radialGradient(
                    colors = listOf(centerLift, Color.Transparent),
                    center = Offset(w * 0.5f, h * 0.40f),
                    radius = maxOf(w, h) * 0.65f
                )
                val aCenter = Offset(w * 0.18f, h * 0.15f)
                val aRadius = maxOf(w, h) * 0.45f
                val aBrush = Brush.radialGradient(listOf(orbA, Color.Transparent), center = aCenter, radius = aRadius)
                val bCenter = Offset(w * 0.84f, h * 0.80f)
                val bRadius = maxOf(w, h) * 0.44f
                val bBrush = Brush.radialGradient(listOf(orbB, Color.Transparent), center = bCenter, radius = bRadius)
                val cCenter = Offset(w * 0.54f, h * 0.46f)
                val cRadius = maxOf(w, h) * 0.34f
                val cBrush = Brush.radialGradient(listOf(orbC, Color.Transparent), center = cCenter, radius = cRadius)
                val step = 44.dp.toPx()

                onDrawBehind {
                    drawRect(brush = liftBrush)
                    drawCircle(brush = aBrush, center = aCenter, radius = aRadius)
                    drawCircle(brush = bBrush, center = bCenter, radius = bRadius)
                    drawCircle(brush = cBrush, center = cCenter, radius = cRadius)
                    var x = 0f
                    while (x < w) {
                        drawLine(gridLine, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
                        x += step
                    }
                    var y = 0f
                    while (y < h) {
                        drawLine(gridLine, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                        y += step
                    }
                }
            },
        content = content
    )
}

@Composable
fun LiquidGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    shadowElevation: Dp = 6.dp,
    darkMode: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.45f,
    tintColor: Color = if (darkMode) Color(0xFF111827).copy(alpha = 0.72f) else Color.White.copy(alpha = 0.80f),
    content: @Composable BoxScope.() -> Unit
) {
    val rimBrush = Brush.linearGradient(
        colors = if (darkMode) {
            listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.06f), Color(0xFF38BDF8).copy(alpha = 0.14f))
        } else {
            listOf(Color.White.copy(alpha = 0.98f), Color(0xFF0F172A).copy(alpha = 0.07f), Color(0xFF0071E3).copy(alpha = 0.10f))
        },
        start = Offset.Zero,
        end = Offset(420f, 320f)
    )
    Box(
        modifier = modifier
            .shadow(
                elevation = shadowElevation,
                shape = shape,
                ambientColor = if (darkMode) Color.Black.copy(alpha = 0.40f) else Color(0xFF0F172A).copy(alpha = 0.08f),
                spotColor = if (darkMode) Color.Black.copy(alpha = 0.40f) else Color(0xFF0F172A).copy(alpha = 0.07f)
            )
            .clip(shape)
            .background(tintColor)
            .border(width = 1.dp, brush = rimBrush, shape = shape),
        content = content
    )
}

@Composable
fun BorderBeamPill(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 999.dp,
    fillColor: Color = MaterialTheme.colorScheme.primary,
    strokeWidth: Dp = 2.dp,
    active: Boolean = true,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit
) {
    val angle = if (active) {
        val infinite = rememberInfiniteTransition(label = "beam_spin")
        val anim = infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 4_200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "beam_angle"
        )
        anim
    } else null
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .shadow(elevation = if (active) 8.dp else 4.dp, shape = shape, spotColor = fillColor.copy(alpha = 0.40f))
            .clip(shape)
            .background(fillColor)
            .drawWithContent {
                drawContent()
                if (active) {
                    val sw = strokeWidth.toPx()
                    val cx = size.width * 0.5f
                    val cy = size.height * 0.5f
                    val rad = ((angle?.value ?: 0f) * PI / 180.0).toFloat()
                    val dx = cos(rad) * size.width * 0.65f
                    val dy = sin(rad) * size.height * 1.4f
                    val brush = Brush.linearGradient(
                        colors = StudioPrismColors,
                        start = Offset(cx - dx, cy - dy),
                        end = Offset(cx + dx, cy + dy)
                    )
                    drawRoundRect(
                        brush = brush,
                        cornerRadius = CornerRadius(if (cornerRadius >= 900.dp) size.height * 0.5f else cornerRadius.toPx()),
                        style = Stroke(width = sw)
                    )
                }
            }
            .pressBounce(onClick = onClick),
        contentAlignment = Alignment.Center,
        content = content
    )
}

@Composable
fun StudioAcousticRings(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    level: Float = 0f,
    active: Boolean = true
) {
    val progress = if (active && level > 0.02f) {
        val transition = rememberInfiniteTransition(label = "acoustic_rings")
        val p = transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2_600, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "ring_progress"
        )
        p
    } else null
    Canvas(modifier = modifier) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val maxR = size.minDimension * 0.50f
        val minR = size.minDimension * 0.30f
        val boost = level.coerceIn(0f, 1f) * 0.14f
        drawCircle(
            color = color.copy(alpha = 0.09f),
            radius = minR * 1.18f,
            center = Offset(cx, cy),
            style = Stroke(width = 1.dp.toPx())
        )
        if (active && level > 0.02f) {
            for (i in 0 until 2) {
                val t = ((progress?.value ?: 0f) + i * 0.5f) % 1f
                val r = minR + (maxR - minR) * (t + boost * t)
                val alpha = ((1f - t) * (0.24f + boost)).coerceIn(0f, 0.45f)
                drawCircle(
                    color = color.copy(alpha = alpha),
                    radius = r,
                    center = Offset(cx, cy),
                    style = Stroke(width = (1.6f - t * 0.8f).dp.toPx())
                )
            }
        }
    }
}

@Composable
fun StudioTelemetryPill(
    label: String,
    dotColor: Color,
    modifier: Modifier = Modifier,
    monoBadge: String? = null,
    pulsing: Boolean = true,
    onClick: (() -> Unit)? = null
) {
    val darkMode = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val pillModifier = if (onClick != null) modifier.pressBounce(onClick = onClick) else modifier
    LiquidGlassSurface(
        modifier = pillModifier,
        shape = RoundedCornerShape(999.dp),
        shadowElevation = 3.dp,
        darkMode = darkMode
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (!monoBadge.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = dotColor.copy(alpha = if (darkMode) 0.22f else 0.12f)
                ) {
                    Text(
                        text = monoBadge,
                        fontFamily = SpaceMonoLabelFamily,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (darkMode) Color.White else dotColor,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun StudioQuickActionTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val darkMode = MaterialTheme.colorScheme.background.luminance() < 0.45f
    LiquidGlassSurface(
        modifier = modifier.pressBounce(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        shadowElevation = 4.dp,
        darkMode = darkMode
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = if (darkMode) 0.22f else 0.12f))
            ) {
                Icon(imageVector = icon, contentDescription = title, tint = accent, modifier = Modifier.size(16.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(text = title, style = MaterialTheme.typography.labelLarge, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                Text(text = subtitle, style = MaterialTheme.typography.labelSmall, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
fun StudioGlassChip(
    label: String,
    icon: ImageVector,
    accent: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val darkMode = MaterialTheme.colorScheme.background.luminance() < 0.45f
    LiquidGlassSurface(
        modifier = modifier.pressBounce(onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        shadowElevation = 3.dp,
        darkMode = darkMode
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = accent, modifier = Modifier.size(14.dp))
            Text(text = label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
        }
    }
}
