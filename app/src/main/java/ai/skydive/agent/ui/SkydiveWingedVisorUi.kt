package ai.skydive.agent.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.ui.theme.SkydivePaletteSpec
import ai.skydive.agent.ui.theme.pressBounce
import ai.skydive.agent.voice.JarvisSessionState

// ============================================================================
// 1. LOGO-SYNCHRONIZED COLOR TOKENS & MATERIAL 3 DUAL-MODE PALETTE
//    Extracted directly from the Skydive Winged-Visor Flagship Mark
// ============================================================================

object WingedVisorTokens {
    // Core Logo Brand DNA
    val MidnightSapphire = Color(0xFF0F1D3D)   // Squircle architectural base
    val DeepCockpit = Color(0xFF0B152E)        // Mid-stage sapphire depth
    val RoyalCobalt = Color(0xFF2563EB)        // Primary brand action & top squircle glow
    val ElectricCobalt = Color(0xFF3B82F6)     // Active borders & focus highlights
    val FrostedSkyCyan = Color(0xFF38BDF8)     // Winged glass refraction & visor pill optics
    val SpecularIceRim = Color(0xFFBAE6FD)     // 1dp top-lit glass rim highlight
    val ObsidianVisor = Color(0xFF070B14)      // Visor capsule & true AMOLED dark canvas
    val PearlRibbon = Color(0xFFFFFFFF)        // Outer wing crest & elevated light surface

    // Light / White Mode Surfaces (Crisp Pearl-Frost, 16.4:1 AAA Ink Contrast)
    val LightCanvas = Color(0xFFF4F7FC)
    val LightCard = Color(0xFFFFFFFF)
    val LightElevatedChip = Color(0xFFEDF2FA)
    val LightSubtleBorder = Color(0xFFE1E8F5)
    val LightPrimaryInk = Color(0xFF0A1224)
    val LightSecondaryInk = Color(0xFF475569)
    val LightMutedInk = Color(0xFF64748B)

    // Dark / Obsidian-Sapphire Mode Surfaces
    val DarkCanvas = Color(0xFF070B14)
    val DarkCard = Color(0xFF0D1526)
    val DarkElevatedChip = Color(0xFF13203B)
    val DarkSubtleBorder = Color(0xFF1E2F52)
    val DarkPrimaryInk = Color(0xFFF8FAFC)
    val DarkSecondaryInk = Color(0xFF94A3B8)

    // 11-State Semantic JARVIS Voice & Safety Accents
    val ListeningEmerald = Color(0xFF10B981)
    val ListeningAqua = Color(0xFF34D399)
    val SpeakingSkyCyan = Color(0xFF38BDF8)
    val ThinkingIris = Color(0xFF818CF8)
    val ExecutingCobalt = Color(0xFF60A5FA)
    val HumanGateAmber = Color(0xFFF59E0B)
    val AlertCoral = Color(0xFFEF4444)
}

/**
 * Drop-in [SkydivePaletteSpec] prepended to `SkydivePalettes` in `SkydiveTheme.kt`.
 */
val WingedVisorPaletteSpec = SkydivePaletteSpec(
    id = "winged_visor",
    label = "Winged Visor",
    swatchHex = 0xFF2563EB,
    glassTopRgb = Triple(15, 29, 61),
    glassMidRgb = Triple(11, 21, 46),
    glassBotRgb = Triple(7, 11, 20),
    glassRimAccentRgb = Triple(186, 230, 253),
    light = lightColorScheme(
        primary = WingedVisorTokens.RoyalCobalt,
        onPrimary = WingedVisorTokens.PearlRibbon,
        primaryContainer = Color(0xFFDBEAFE),
        onPrimaryContainer = WingedVisorTokens.MidnightSapphire,
        secondary = Color(0xFF0284C7),
        onSecondary = WingedVisorTokens.PearlRibbon,
        tertiary = WingedVisorTokens.ListeningEmerald,
        background = WingedVisorTokens.LightCanvas,
        onBackground = WingedVisorTokens.LightPrimaryInk,
        surface = WingedVisorTokens.LightCard,
        onSurface = WingedVisorTokens.LightPrimaryInk,
        surfaceVariant = WingedVisorTokens.LightElevatedChip,
        onSurfaceVariant = WingedVisorTokens.LightSecondaryInk,
        outline = WingedVisorTokens.LightSubtleBorder,
        error = Color(0xFFDC2626)
    ),
    dark = darkColorScheme(
        primary = WingedVisorTokens.FrostedSkyCyan,
        onPrimary = WingedVisorTokens.ObsidianVisor,
        primaryContainer = WingedVisorTokens.MidnightSapphire,
        onPrimaryContainer = Color(0xFFE0F2FE),
        secondary = WingedVisorTokens.ExecutingCobalt,
        onSecondary = WingedVisorTokens.ObsidianVisor,
        tertiary = WingedVisorTokens.ListeningAqua,
        background = WingedVisorTokens.DarkCanvas,
        onBackground = WingedVisorTokens.DarkPrimaryInk,
        surface = WingedVisorTokens.DarkCard,
        onSurface = WingedVisorTokens.DarkPrimaryInk,
        surfaceVariant = WingedVisorTokens.DarkElevatedChip,
        onSurfaceVariant = WingedVisorTokens.DarkSecondaryInk,
        outline = WingedVisorTokens.DarkSubtleBorder,
        error = Color(0xFFF87171)
    )
)

// ============================================================================
// 2. UI STATE MODELS
// ============================================================================

@Immutable
data class VerifiedPipelineUiItem(
    val id: String,
    val toolName: String,
    val summary: String,
    val latencyLabel: String,
    val verifiedOk: Boolean = true
)

@Immutable
data class HumanApprovalUiModel(
    val toolName: String,
    val title: String,
    val recipientOrTarget: String,
    val payloadPreview: String,
    val confirmLabel: String = "Allow & Execute",
    val isDestructive: Boolean = false
)

// ============================================================================
// 3. GPU-ACCELERATED VECTOR WINGED-VISOR EMBLEM (60-120 FPS COMPOSE CANVAS)
// ============================================================================

@Composable
fun WingedVisorEmblem(
    sessionState: JarvisSessionState,
    audioLevel: Float,
    modifier: Modifier = Modifier,
    emblemSize: Dp = 148.dp
) {
    val infinite = rememberInfiniteTransition(label = "winged_visor_motion")

    val floatPhase by infinite.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "visor_float"
    )

    val ringPulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "visor_ring_pulse"
    )

    val blinkCycle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "visor_blink"
    )

    val smoothAudio by animateFloatAsState(
        targetValue = audioLevel.coerceIn(0f, 1f),
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "visor_audio"
    )

    val opticColor by animateColorAsState(
        targetValue = resolveStateAccentColor(sessionState),
        animationSpec = tween(320),
        label = "visor_optic_color"
    )

    val isActiveSession = sessionState != JarvisSessionState.IDLE &&
        sessionState != JarvisSessionState.STOPPED

    Spacer(modifier = modifier.size(emblemSize).drawWithCache {
        val w = size.width
        val h = size.height
        val cx = w * 0.5f
        val cy = h * 0.5f

        // 2. Inner Frosted Sky-Cyan Refracted Wing Planes (< >)
        val frostBrush = Brush.linearGradient(
            colors = listOf(
                WingedVisorTokens.FrostedSkyCyan.copy(alpha = 0.86f),
                WingedVisorTokens.RoyalCobalt.copy(alpha = 0.62f)
            ),
            start = Offset(0f, cy - h * 0.32f),
            end = Offset(w, cy + h * 0.32f)
        )

        val leftInnerWing = Path().apply {
            moveTo(cx - w * 0.06f, cy - h * 0.34f)
            cubicTo(cx - w * 0.34f, cy - h * 0.18f, cx - w * 0.41f, cy - h * 0.08f, cx - w * 0.41f, cy)
            cubicTo(cx - w * 0.41f, cy + h * 0.08f, cx - w * 0.34f, cy + h * 0.18f, cx - w * 0.06f, cy + h * 0.34f)
            cubicTo(cx - w * 0.06f, cy + h * 0.23f, cx - w * 0.28f, cy + h * 0.11f, cx - w * 0.28f, cy)
            cubicTo(cx - w * 0.28f, cy - h * 0.11f, cx - w * 0.06f, cy - h * 0.23f, cx - w * 0.06f, cy - h * 0.34f)
            close()
        }

        val rightInnerWing = Path().apply {
            moveTo(cx + w * 0.06f, cy - h * 0.34f)
            cubicTo(cx + w * 0.34f, cy - h * 0.18f, cx + w * 0.41f, cy - h * 0.08f, cx + w * 0.41f, cy)
            cubicTo(cx + w * 0.41f, cy + h * 0.08f, cx + w * 0.34f, cy + h * 0.18f, cx + w * 0.06f, cy + h * 0.34f)
            cubicTo(cx + w * 0.06f, cy + h * 0.23f, cx + w * 0.28f, cy + h * 0.11f, cx + w * 0.28f, cy)
            cubicTo(cx + w * 0.28f, cy - h * 0.11f, cx + w * 0.06f, cy - h * 0.23f, cx + w * 0.06f, cy - h * 0.34f)
            close()
        }

        // 3. Outer Sculpted Pearl-White Aerodynamic Wing Ribbons
        val pearlBrush = Brush.linearGradient(
            colors = listOf(Color.White, Color(0xFFDCEBFF)),
            start = Offset(cx, cy - h * 0.38f),
            end = Offset(cx, cy + h * 0.38f)
        )

        val leftOuterWing = Path().apply {
            moveTo(cx - w * 0.06f, cy - h * 0.38f)
            cubicTo(cx - w * 0.39f, cy - h * 0.21f, cx - w * 0.47f, cy - h * 0.09f, cx - w * 0.47f, cy)
            cubicTo(cx - w * 0.47f, cy + h * 0.09f, cx - w * 0.39f, cy + h * 0.21f, cx - w * 0.06f, cy + h * 0.38f)
            lineTo(cx - w * 0.06f, cy + h * 0.29f)
            cubicTo(cx - w * 0.32f, cy + h * 0.15f, cx - w * 0.38f, cy + h * 0.07f, cx - w * 0.38f, cy)
            cubicTo(cx - w * 0.38f, cy - h * 0.07f, cx - w * 0.32f, cy - h * 0.15f, cx - w * 0.06f, cy - h * 0.29f)
            close()
        }

        val rightOuterWing = Path().apply {
            moveTo(cx + w * 0.06f, cy - h * 0.38f)
            cubicTo(cx + w * 0.39f, cy - h * 0.21f, cx + w * 0.47f, cy - h * 0.09f, cx + w * 0.47f, cy)
            cubicTo(cx + w * 0.47f, cy + h * 0.09f, cx + w * 0.39f, cy + h * 0.21f, cx + w * 0.06f, cy + h * 0.38f)
            lineTo(cx + w * 0.06f, cy + h * 0.29f)
            cubicTo(cx + w * 0.32f, cy + h * 0.15f, cx + w * 0.38f, cy + h * 0.07f, cx + w * 0.38f, cy)
            cubicTo(cx + w * 0.38f, cy - h * 0.07f, cx + w * 0.32f, cy - h * 0.15f, cx + w * 0.06f, cy - h * 0.29f)
            close()
        }

        // 4. Central Obsidian-Glass Visor Capsule
        val visorW = w * 0.42f
        val visorH = h * 0.26f
        val visorTopLeft = Offset(cx - visorW * 0.5f, cy - visorH * 0.5f)
        val visorCorner = CornerRadius(visorH * 0.5f, visorH * 0.5f)

        val visorBrush = Brush.verticalGradient(
            colors = listOf(Color(0xFF13203B), WingedVisorTokens.ObsidianVisor, Color(0xFF0B1324)),
            startY = visorTopLeft.y,
            endY = visorTopLeft.y + visorH
        )
        val outerHaloStroke = Stroke(width = 1.6.dp.toPx())
        val innerHaloStroke = Stroke(width = 1.2.dp.toPx())
        val visorStroke = Stroke(width = 1.4.dp.toPx())
        val eyeStroke = Stroke(width = 1.5.dp.toPx())

        // Keep the geometry in local coordinates. Only the translation and eyes move.
        onDrawBehind {
            translate(top = floatPhase * h * 0.022f) {
                // 1. Expanding Acoustic / Neural Halo Rings when Active
                if (isActiveSession) {
                    val baseRadius = w * 0.30f
                    val maxExpand = w * (0.18f + smoothAudio * 0.12f)
                    val r1 = baseRadius + ringPulse * maxExpand
                    val a1 = (1f - ringPulse) * 0.38f
                    drawCircle(
                        color = opticColor.copy(alpha = a1),
                        radius = r1,
                        center = Offset(cx, cy),
                        style = outerHaloStroke
                    )
                    val p2 = (ringPulse + 0.5f) % 1f
                    val r2 = baseRadius + p2 * maxExpand
                    val a2 = (1f - p2) * 0.26f
                    drawCircle(
                        color = WingedVisorTokens.SpecularIceRim.copy(alpha = a2),
                        radius = r2,
                        center = Offset(cx, cy),
                        style = innerHaloStroke
                    )
                }

                drawPath(leftInnerWing, brush = frostBrush)
                drawPath(rightInnerWing, brush = frostBrush)
                drawPath(leftOuterWing, brush = pearlBrush)
                drawPath(rightOuterWing, brush = pearlBrush)
                drawRoundRect(
                    brush = visorBrush,
                    topLeft = visorTopLeft,
                    size = Size(visorW, visorH),
                    cornerRadius = visorCorner
                )
                drawRoundRect(
                    color = opticColor.copy(alpha = 0.48f),
                    topLeft = visorTopLeft,
                    size = Size(visorW, visorH),
                    cornerRadius = visorCorner,
                    style = visorStroke
                )

                // Top Visor Specular Glass Highlight
                drawLine(
                    color = WingedVisorTokens.SpecularIceRim.copy(alpha = 0.55f),
                    start = Offset(cx - visorW * 0.24f, visorTopLeft.y + 2.5.dp.toPx()),
                    end = Offset(cx + visorW * 0.24f, visorTopLeft.y + 2.5.dp.toPx()),
                    strokeWidth = 1.4.dp.toPx(),
                    cap = StrokeCap.Round
                )

                // 5. Intelligent Optical Pill Eyes (Blink + Audio-Reactive Height)
                val blinkScale = if (blinkCycle in 0.94f..0.98f) 0.15f else 1f
                val audioBoost = if (sessionState == JarvisSessionState.SPEAKING || sessionState == JarvisSessionState.LISTENING) {
                    1f + smoothAudio * 0.28f
                } else {
                    1f
                }
                val eyeW = w * 0.048f
                val eyeH = (visorH * 0.44f * blinkScale * audioBoost).coerceAtLeast(3.dp.toPx())
                val eyeSpacing = visorW * 0.17f
                val eyeRadius = CornerRadius(eyeW * 0.5f, eyeW * 0.5f)

                repeat(2) { index ->
                    val eyeCenterX = if (index == 0) cx - eyeSpacing else cx + eyeSpacing
                    // Outer optical bloom
                    drawRoundRect(
                        color = opticColor.copy(alpha = 0.35f),
                        topLeft = Offset(eyeCenterX - eyeW * 0.85f, cy - eyeH * 0.65f),
                        size = Size(eyeW * 1.7f, eyeH * 1.3f),
                        cornerRadius = CornerRadius(eyeW, eyeW)
                    )
                    // Crisp white-cyan optical core
                    drawRoundRect(
                        color = Color.White,
                        topLeft = Offset(eyeCenterX - eyeW * 0.5f, cy - eyeH * 0.5f),
                        size = Size(eyeW, eyeH),
                        cornerRadius = eyeRadius
                    )
                    drawRoundRect(
                        color = opticColor,
                        topLeft = Offset(eyeCenterX - eyeW * 0.5f, cy - eyeH * 0.5f),
                        size = Size(eyeW, eyeH),
                        cornerRadius = eyeRadius,
                        style = eyeStroke
                    )
                }
            }
        }
    })
}

// ============================================================================
// 4. WORLD-CLASS COCKPIT HOME SCREEN & MODULAR CARDS (LIGHT + DARK MODE)
// ============================================================================

@Composable
fun SkydiveWorldClassHomeScreen(
    sessionState: JarvisSessionState,
    audioLevel: Float,
    liveCaption: String,
    activeContextLabel: String,
    agentModeLabel: String,
    latencyBadgeText: String,
    pipelineBadgeText: String,
    recentPipelineItems: List<VerifiedPipelineUiItem>,
    isDarkTheme: Boolean = isSystemInDarkTheme(),
    onToggleSessionOrBargeIn: () -> Unit,
    onStopSession: (() -> Unit)? = null,
    onOpenLiveCallOverlay: () -> Unit,
    onQuickPromptClick: (String) -> Unit,
    onToggleTheme: () -> Unit,
    modifier: Modifier = Modifier
) {
    val quickPrompts = remember {
        listOf(
            "What do you remember?",
            "Open YouTube",
            "Check my inbox",
            "Photo to hologram"
        )
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            SkydiveTopBar(
                isDarkTheme = isDarkTheme,
                onToggleTheme = onToggleTheme
            )
        }

        item {
            WingedVisorCockpitHeroCard(
                sessionState = sessionState,
                audioLevel = audioLevel,
                liveCaption = liveCaption,
                latencyBadgeText = latencyBadgeText,
                onPrimarySessionAction = onToggleSessionOrBargeIn,
                onStopSession = onStopSession,
                onOpenLiveCall = onOpenLiveCallOverlay
            )
        }

        item {
            ActiveContextMemoryBar(
                activeContextLabel = activeContextLabel,
                agentModeLabel = agentModeLabel
            )
        }

        item {
            QuickVoicePromptRow(
                prompts = quickPrompts,
                onPromptClick = onQuickPromptClick
            )
        }

        item {
            CreatorChannelsConnectStrip()
        }

        if (recentPipelineItems.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "RECENT ACTIVITY",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = pipelineBadgeText,
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            items(recentPipelineItems, key = { it.id }) { item ->
                VerifiedExecutionRow(item = item)
            }
        }
    }
}

@Composable
fun SkydiveTopBar(
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                WingedVisorTokens.RoyalCobalt,
                                WingedVisorTokens.MidnightSapphire
                            )
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                WingedVisorEmblem(
                    sessionState = JarvisSessionState.IDLE,
                    audioLevel = 0f,
                    emblemSize = 30.dp
                )
            }

            Column {
                Text(
                    text = "JARVIS AI",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(WingedVisorTokens.ListeningEmerald)
                    )
                    Text(
                        text = "Full-Duplex Companion",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            IconButton(
                onClick = onToggleTheme,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = if (isDarkTheme) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                    contentDescription = "Toggle Light or Dark Theme",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}

@Composable
fun WingedVisorCockpitHeroCard(
    sessionState: JarvisSessionState,
    audioLevel: Float,
    liveCaption: String,
    latencyBadgeText: String,
    onPrimarySessionAction: () -> Unit,
    onOpenLiveCall: () -> Unit,
    modifier: Modifier = Modifier,
    onStopSession: (() -> Unit)? = null,
    customCenterStage: (@Composable () -> Unit)? = null
) {
    val accentColor by animateColorAsState(
        targetValue = resolveStateAccentColor(sessionState),
        animationSpec = tween(300),
        label = "hero_state_accent"
    )

    val sessionActive = sessionState != JarvisSessionState.IDLE &&
        sessionState != JarvisSessionState.STOPPED

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = Color.Transparent,
        border = BorderStroke(
            width = 1.dp,
            brush = Brush.verticalGradient(
                colors = listOf(
                    WingedVisorTokens.SpecularIceRim.copy(alpha = 0.44f),
                    WingedVisorTokens.RoyalCobalt.copy(alpha = 0.20f)
                )
            )
        ),
        shadowElevation = 10.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            WingedVisorTokens.RoyalCobalt,
                            Color(0xFF142B63),
                            WingedVisorTokens.DeepCockpit
                        ),
                        center = Offset(720f, 120f),
                        radius = 960f
                    )
                )
                .padding(horizontal = 18.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top Telemetry Strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.48f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(accentColor)
                        )
                        Text(
                            text = sessionState.label,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                if (latencyBadgeText.isNotBlank()) {
                    Text(
                        text = latencyBadgeText,
                        color = WingedVisorTokens.SpecularIceRim.copy(alpha = 0.90f),
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Center Living Companion Stage (WingedVisorEmblem OR custom JarvisRobotCompanion)
            Box(
                modifier = Modifier.pressBounce(onClick = onPrimarySessionAction),
                contentAlignment = Alignment.Center
            ) {
                if (customCenterStage != null) {
                    customCenterStage()
                } else {
                    WingedVisorEmblem(
                        sessionState = sessionState,
                        audioLevel = audioLevel,
                        emblemSize = 164.dp
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Smooth Animated Live Voice Caption
            AnimatedContent(
                targetState = liveCaption,
                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
                label = "cockpit_live_caption"
            ) { captionText ->
                Text(
                    text = captionText,
                    color = Color(0xFFE0F2FE),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Primary Action Row: Start / Barge-In + Explicit Stop (when active) + Full Live Call
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onPrimarySessionAction,
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = WingedVisorTokens.PearlRibbon,
                        contentColor = WingedVisorTokens.LightPrimaryInk
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                if (sessionActive) accentColor else WingedVisorTokens.RoyalCobalt
                            )
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                    Text(
                        text = when {
                            !sessionActive -> "Start JARVIS AI Session"
                            sessionState == JarvisSessionState.SPEAKING -> "Tap to Barge-In"
                            sessionState == JarvisSessionState.PROCESSING -> "Tap to Interrupt"
                            else -> "Session Live"
                        },
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (sessionActive && onStopSession != null) {
                    Surface(
                        onClick = onStopSession,
                        shape = RoundedCornerShape(16.dp),
                        color = WingedVisorTokens.AlertCoral.copy(alpha = 0.88f),
                        modifier = Modifier.height(46.dp)
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Stop,
                                contentDescription = "Stop Session",
                                tint = Color.White,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }

                Surface(
                    onClick = onOpenLiveCall,
                    shape = RoundedCornerShape(16.dp),
                    color = WingedVisorTokens.FrostedSkyCyan.copy(alpha = 0.22f),
                    border = BorderStroke(1.dp, WingedVisorTokens.SpecularIceRim.copy(alpha = 0.40f)),
                    modifier = Modifier.height(46.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = "Open Full-Screen Live Call",
                            tint = Color.White,
                            modifier = Modifier.size(17.dp)
                        )
                        Text(
                            text = "Call",
                            color = Color.White,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ActiveContextMemoryBar(
    activeContextLabel: String,
    agentModeLabel: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Layers,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(17.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "CONTEXT MEMORY",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.7.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = activeContextLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(9.dp),
                color = WingedVisorTokens.ListeningEmerald.copy(alpha = 0.14f)
            ) {
                Text(
                    text = agentModeLabel,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = WingedVisorTokens.ListeningEmerald
                )
            }
        }
    }
}

@Composable
fun QuickVoicePromptRow(
    prompts: List<String>,
    onPromptClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        prompts.forEach { prompt ->
            Surface(
                onClick = { onPromptClick(prompt) },
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Text(
                    text = "\"$prompt\"",
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

/**
 * Compact dual-pill creator connect strip linking straight to Balaram Reddy's YouTube & WhatsApp Channel.
 */
@Composable
fun CreatorChannelsConnectStrip(
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    val ytUrl = remember { AgentPrefs.getYouTubeChannelUrl(ctx) }
    val waUrl = remember { AgentPrefs.getWhatsAppChannelUrl(ctx) }

    fun launch(url: String) {
        val clean = url.trim()
        if (clean.isEmpty()) return
        val full = if (clean.startsWith("http://") || clean.startsWith("https://")) clean else "https://$clean"
        runCatching {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(full))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            onClick = { launch(ytUrl) },
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.weight(1f)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(Color(0xFFDC2626))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "YouTube",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "YouTube",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                    Text(
                        text = "@Balaram Reddy",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFDC2626),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Surface(
            onClick = { launch(waUrl) },
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.weight(1f)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(Color(0xFF16A34A))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.NotificationsActive,
                        contentDescription = "WhatsApp Channel",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "WhatsApp",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                    Text(
                        text = "Join channel",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF16A34A),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun VerifiedExecutionRow(
    item: VerifiedPipelineUiItem,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = if (item.verifiedOk) WingedVisorTokens.FrostedSkyCyan else WingedVisorTokens.AlertCoral,
                    modifier = Modifier.size(17.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.summary,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${item.toolName} · ${item.latencyLabel}",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text(
                text = if (item.verifiedOk) "VERIFIED" else "FAILED",
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = if (item.verifiedOk) WingedVisorTokens.ListeningEmerald else WingedVisorTokens.AlertCoral
            )
        }
    }
}

// ============================================================================
// 5. FULL-SCREEN SPATIAL LIVE VOICE CALL OVERLAY
// ============================================================================

@Composable
fun WingedVisorLiveCallScreen(
    sessionState: JarvisSessionState,
    audioLevel: Float,
    elapsedTimerText: String,
    liveTranscript: String,
    isMuted: Boolean,
    activeVoiceLabel: String = "Live Voice",
    showCaptions: Boolean = true,
    onToggleMute: () -> Unit,
    onBargeIn: () -> Unit,
    onEndCall: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accentColor by animateColorAsState(
        targetValue = if (isMuted) WingedVisorTokens.HumanGateAmber else resolveStateAccentColor(sessionState),
        animationSpec = tween(320),
        label = "call_accent"
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        WingedVisorTokens.MidnightSapphire,
                        Color(0xFF0A1224),
                        WingedVisorTokens.ObsidianVisor
                    )
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "JARVIS AI LIVE VOICE",
                    color = WingedVisorTokens.FrostedSkyCyan,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
                Text(
                    text = activeVoiceLabel,
                    color = WingedVisorTokens.DarkSecondaryInk,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Surface(
                shape = CircleShape,
                color = Color.White.copy(alpha = 0.08f),
                border = BorderStroke(1.dp, WingedVisorTokens.SpecularIceRim.copy(alpha = 0.22f))
            ) {
                Text(
                    text = elapsedTimerText,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    color = Color.White,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 8.dp)
        ) {
            WingedVisorEmblem(
                sessionState = sessionState,
                audioLevel = if (isMuted) 0f else audioLevel,
                emblemSize = 216.dp,
                modifier = Modifier.pressBounce(onClick = onBargeIn)
            )

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = if (isMuted) "Microphone Muted" else "${sessionState.label} · Tap to Barge-In",
                color = accentColor,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(10.dp))

            if (showCaptions && liveTranscript.isNotBlank()) {
                Text(
                    text = liveTranscript,
                    color = Color(0xFFE2E8F0),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                Spacer(modifier = Modifier.height(44.dp))
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            color = Color.White.copy(alpha = 0.08f),
            border = BorderStroke(1.dp, WingedVisorTokens.SpecularIceRim.copy(alpha = 0.22f))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = onToggleMute,
                    shape = RoundedCornerShape(18.dp),
                    color = if (isMuted) WingedVisorTokens.HumanGateAmber.copy(alpha = 0.24f) else Color.Transparent
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = if (isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                            contentDescription = "Toggle Mute",
                            tint = if (isMuted) WingedVisorTokens.HumanGateAmber else Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (isMuted) "Muted" else "Mic Live",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Surface(
                    onClick = onBargeIn,
                    shape = RoundedCornerShape(18.dp),
                    color = WingedVisorTokens.FrostedSkyCyan.copy(alpha = 0.18f),
                    border = BorderStroke(1.dp, WingedVisorTokens.FrostedSkyCyan.copy(alpha = 0.38f))
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = "Barge-In Now",
                            tint = WingedVisorTokens.FrostedSkyCyan,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Barge-In",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Surface(
                    onClick = onEndCall,
                    shape = RoundedCornerShape(18.dp),
                    color = WingedVisorTokens.AlertCoral
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CallEnd,
                            contentDescription = "End Voice Session",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "End",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

// ============================================================================
// 6. 1-TAP + HANDS-FREE VOICE HUMAN APPROVAL BOTTOM SHEET
// ============================================================================

@Composable
fun HumanApprovalBottomSheetContent(
    model: HumanApprovalUiModel,
    onApprove: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = WingedVisorTokens.HumanGateAmber.copy(alpha = 0.15f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = WingedVisorTokens.HumanGateAmber,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "Review action",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = WingedVisorTokens.HumanGateAmber
                        )
                    }
                }

                if (model.toolName.isNotBlank()) {
                    Text(
                        text = model.toolName,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text(
                text = model.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = model.recipientOrTarget,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (model.payloadPreview.isNotBlank()) {
                        Text(
                            text = model.payloadPreview,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Text(
                text = when (model.toolName) {
                    "whatsapp_message", "send_sms" -> "Say “Yes, send it” or tap below. Say “Cancel” to stop."
                    "call_contact" -> "Say “Yes, call now” or tap below. Say “Cancel” to stop."
                    else -> "Review the action, then choose below."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Cancel", fontWeight = FontWeight.SemiBold)
                }

                Button(
                    onClick = onApprove,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (model.isDestructive) WingedVisorTokens.AlertCoral else WingedVisorTokens.RoyalCobalt,
                        contentColor = Color.White
                    )
                ) {
                    Text(model.confirmLabel.ifBlank { "Allow & Execute" }, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private fun resolveStateAccentColor(state: JarvisSessionState): Color = when (state) {
    JarvisSessionState.LISTENING,
    JarvisSessionState.RECOGNIZING_SPEECH -> WingedVisorTokens.ListeningAqua
    JarvisSessionState.SPEAKING -> WingedVisorTokens.SpeakingSkyCyan
    JarvisSessionState.PROCESSING,
    JarvisSessionState.CONNECTING -> WingedVisorTokens.ThinkingIris
    JarvisSessionState.EXECUTING_TASK -> WingedVisorTokens.ExecutingCobalt
    JarvisSessionState.INTERRUPTED,
    JarvisSessionState.PAUSED,
    JarvisSessionState.RECONNECTING -> WingedVisorTokens.HumanGateAmber
    JarvisSessionState.IDLE,
    JarvisSessionState.STOPPED -> WingedVisorTokens.FrostedSkyCyan
}
