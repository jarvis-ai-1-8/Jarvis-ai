package ai.skydive.agent.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun DeepDiveThinkingIndicator(
    modifier: Modifier = Modifier,
    label: String = "Thinking"
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val transition = rememberInfiniteTransition(label = "deep_dive_thinking")

    val ringScale by transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 2.05f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1650, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "dd_ring_scale"
    )
    val ringAlpha by transition.animateFloat(
        initialValue = 0.80f,
        targetValue = 0.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1650, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "dd_ring_alpha"
    )
    val shimmerX by transition.animateFloat(
        initialValue = -160f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1850, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "dd_text_shimmer"
    )

    val accentDot = if (dark) Color(0xFF38BDF8) else Color(0xFF0284C7)
    val pillBg = if (dark) Color.White.copy(alpha = 0.055f) else Color(0xFF0F172A).copy(alpha = 0.045f)
    val pillBorder = if (dark) Color.White.copy(alpha = 0.10f) else Color(0xFF0F172A).copy(alpha = 0.09f)
    val shimmerBase = if (dark) Color(0xFF94A3B8) else Color(0xFF64748B)
    val shimmerPeak = if (dark) Color(0xFFF8FAFC) else Color(0xFF0F172A)

    val shimmerBrush = Brush.linearGradient(
        colors = listOf(shimmerBase, shimmerPeak, shimmerBase),
        start = Offset(shimmerX, 0f),
        end = Offset(shimmerX + 140f, 0f)
    )

    Surface(
        modifier = modifier.padding(vertical = 4.dp),
        shape = RoundedCornerShape(999.dp),
        color = pillBg,
        border = BorderStroke(1.dp, pillBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(12.dp)) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .graphicsLayer(scaleX = ringScale, scaleY = ringScale, alpha = ringAlpha)
                        .border(1.4.dp, accentDot, CircleShape)
                )
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(accentDot, CircleShape)
                )
            }
            Text(
                text = label,
                style = TextStyle(
                    brush = shimmerBrush,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.1.sp
                )
            )
        }
    }
}

@Composable
fun CollapsibleThoughtSummary(
    thoughtText: String,
    durationSec: Int = 1,
    modifier: Modifier = Modifier
) {
    if (thoughtText.isBlank()) return
    var expanded by remember(thoughtText) { mutableStateOf(false) }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val pillBg = if (dark) Color.White.copy(alpha = 0.04f) else Color(0xFF0F172A).copy(alpha = 0.04f)
    val pillBorder = if (dark) Color.White.copy(alpha = 0.09f) else Color(0xFF0F172A).copy(alpha = 0.08f)

    Column(modifier = modifier.padding(bottom = 6.dp)) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = pillBg,
            border = BorderStroke(1.dp, pillBorder),
            modifier = Modifier.clickable { expanded = !expanded }
        ) {
            Text(
                text = if (expanded) "Thought for ${durationSec.coerceAtLeast(1)}s ▴" else "Thought for ${durationSec.coerceAtLeast(1)}s ▾",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(180)) + expandVertically(),
            exit = fadeOut(tween(140)) + shrinkVertically()
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = pillBg,
                border = BorderStroke(1.dp, pillBorder),
                modifier = Modifier
                    .padding(top = 6.dp)
                    .widthIn(max = 300.dp)
            ) {
                Text(
                    text = thoughtText.trim(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                )
            }
        }
    }
}
