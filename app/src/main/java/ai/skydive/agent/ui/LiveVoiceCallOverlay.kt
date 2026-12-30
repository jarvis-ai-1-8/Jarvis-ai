package ai.skydive.agent.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.scale
import ai.skydive.agent.service.McpState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.skydive.agent.service.VoiceOrbState
import ai.skydive.agent.ui.theme.pressBounce
import ai.skydive.agent.voice.JarvisSessionManager
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Full-screen live phone-call experience (inspired by ChatGPT Voice Mode & Gemini Live):
 * - Zero boxy cards, zero Google-Voice chrome, zero repeated chimes
 * - Fluid audio-reactive plasma orb synced to live user mic RMS AND live 44.1 kHz Cartesia PCM amplitude
 * - Tap the orb anytime to interrupt Jarvis mid-sentence
 * - Authentic 3-button bottom call dock: Mute · CC Captions · End Call (red)
 */
@Composable
fun LiveVoiceCallOverlay(
    orbState: VoiceOrbState,
    caption: String,
    activeVoiceLabel: String,
    callStartedAtMs: Long,
    isMuted: Boolean,
    characterId: String = "aero",
    pendingConfirmation: ai.skydive.agent.core.PendingConfirmation? = null,
    onConfirmSensitiveAction: (ai.skydive.agent.core.PendingConfirmation) -> Unit = {},
    onCancelSensitiveAction: () -> Unit = {},
    onInterrupt: () -> Unit,
    onToggleMute: () -> Unit,
    onFloatCall: () -> Unit,
    onEndCall: () -> Unit
) {
    androidx.activity.compose.BackHandler { onFloatCall() }
    val haptic = LocalHapticFeedback.current
    var showCaptions by remember { mutableStateOf(true) }
    var showReportDialog by remember { mutableStateOf(false) }

    if (showReportDialog) {
        ReportAiResponseDialog(onDismiss = { showReportDialog = false })
    }

    // Observed only by the two drawing components below.
    val level = when {
        isMuted -> null
        orbState == VoiceOrbState.LISTENING -> McpState.micRmsDb.collectAsState()
        orbState == VoiceOrbState.SPEAKING -> McpState.speakAmplitude.collectAsState()
        else -> null
    }

    val primaryColor by animateColorAsState(
        targetValue = when {
            isMuted -> Color(0xFFF59E0B)
            orbState == VoiceOrbState.SPEAKING -> Color(0xFF38BDF8)
            orbState == VoiceOrbState.LISTENING -> Color(0xFF34D399)
            orbState == VoiceOrbState.THINKING -> Color(0xFFA78BFA)
            else -> Color(0xFF60A5FA)
        },
        animationSpec = tween(420),
        label = "live_call_primary"
    )
    val secondaryColor by animateColorAsState(
        targetValue = when {
            isMuted -> Color(0xFF78350F)
            orbState == VoiceOrbState.SPEAKING -> Color(0xFF0284C7)
            orbState == VoiceOrbState.LISTENING -> Color(0xFF06B6D4)
            orbState == VoiceOrbState.THINKING -> Color(0xFFEC4899)
            else -> Color(0xFF3B82F6)
        },
        animationSpec = tween(420),
        label = "live_call_secondary"
    )

    val statusText = when {
        isMuted -> "Mic muted"
        orbState == VoiceOrbState.SPEAKING -> "Tap orb to interrupt"
        orbState == VoiceOrbState.THINKING -> rememberThinkingStageCaption(active = true)
        orbState == VoiceOrbState.LISTENING -> "Listening…"
        else -> "Live"
    }

    // Floating subtitle shows latest 18 words cleanly without boxy borders
    val displayCaption = remember(caption, statusText, isMuted) {
        if (isMuted || caption.trim().trimEnd('.', '…').equals(statusText.trimEnd('.', '…'), ignoreCase = true)) ""
        else {
            val words = caption.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.size > 18) "…" + words.takeLast(18).joinToString(" ") else words.joinToString(" ")
        }
    }

    Box(
        modifier = Modifier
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
    ) {
            LiveGlow(level, orbState, isMuted, primaryColor, secondaryColor)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // 1. Floating Liquid Glass call header (Zane Motion + Apple Porcelain dark glass)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                LiquidGlassSurface(
                    shape = RoundedCornerShape(999.dp),
                    shadowElevation = 6.dp,
                    darkMode = true,
                    tintColor = Color(0xFF0B1220).copy(alpha = 0.72f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (isMuted) Color(0xFFF59E0B) else Color(0xFF34D399))
                        )
                        Text(
                            text = "JARVIS AI",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White
                        )
                        LiveTimer(callStartedAtMs)
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LiquidGlassSurface(
                        shape = RoundedCornerShape(999.dp),
                        shadowElevation = 4.dp,
                        darkMode = true,
                        tintColor = if (showCaptions) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f),
                        modifier = Modifier.pressBounce { showCaptions = !showCaptions }
                    ) {
                        Text(
                            text = "CC",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (showCaptions) Color.White else Color.White.copy(alpha = 0.55f),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }

                    LiquidGlassSurface(
                        shape = RoundedCornerShape(999.dp),
                        shadowElevation = 4.dp,
                        darkMode = true,
                        tintColor = Color.White.copy(alpha = 0.10f),
                        modifier = Modifier.pressBounce { showReportDialog = true }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Flag,
                            contentDescription = "Report AI response",
                            tint = Color.White.copy(alpha = 0.78f),
                            modifier = Modifier
                                .padding(horizontal = 9.dp, vertical = 6.dp)
                                .size(14.dp)
                        )
                    }

                    androidx.compose.material3.TextButton(onClick=onFloatCall) {
                        Text("Float", color=Color.White, fontWeight=FontWeight.SemiBold)
                    }
                }
            }

            // 2. Centerpiece Winged-Visor Emblem (or Fluid Plasma Sphere) + floating caption
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                val currentDossier by McpState.holoDossier.collectAsState()
                val activeLesson by ai.skydive.agent.education.VisualLessonState.lesson.collectAsState()
                val brief = currentDossier?.brief?.takeIf { it.presentable }
                if (activeLesson != null) {
                    VisualLessonPanel(
                        lesson = activeLesson!!,
                        darkMode = true,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        onSpeakCard = null,
                        onRequestFlowMedia = { lesson, card ->
                            if (McpState.isAgentActivelyListening()) {
                                val prompt = ai.skydive.agent.education.VisualLessonEngine.buildTransparentFlowPrompt(
                                    topic = lesson.title, cardBadge = card.badge, cardTitle = card.title
                                )
                                val payload = kotlinx.serialization.json.buildJsonObject {
                                    put("lesson_id", kotlinx.serialization.json.JsonPrimitive(lesson.id))
                                    put("topic", kotlinx.serialization.json.JsonPrimitive(lesson.title))
                                    put("card_badge", kotlinx.serialization.json.JsonPrimitive(card.badge))
                                    put("card_title", kotlinx.serialization.json.JsonPrimitive(card.title))
                                    put("media_type", kotlinx.serialization.json.JsonPrimitive("image"))
                                    put("transparent", kotlinx.serialization.json.JsonPrimitive(true))
                                    put("flow_prompt", kotlinx.serialization.json.JsonPrimitive(prompt))
                                    put("callback_tool", kotlinx.serialization.json.JsonPrimitive("attach_visual_lesson_media"))
                                }
                                McpState.enqueueUserMessage("[VISUAL_MEDIA_TASK] $payload", source = "visual_flow_mcp")
                                ai.skydive.agent.education.VisualLessonState.markCardPending(card.badge, "image")
                            } else {
                                ai.skydive.agent.education.VisualLessonState.setMediaStatus("Pair AntiGem + Google Flow for HD transparent renders")
                            }
                        },
                        onClose = { ai.skydive.agent.education.VisualLessonState.dismiss() }
                    )
                } else if (brief != null) {
                    ai.skydive.agent.overlay.BriefingPanel(brief, true, Modifier.fillMaxWidth().weight(1f))
                } else {
                TaskProgress()
                LiveCompanion(level, orbState, isMuted, characterId, onInterrupt)

                Spacer(modifier = Modifier.height(10.dp))

                AnimatedContent(
                    targetState = statusText,
                    transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
                    label = "live_status_text"
                ) { lbl ->
                    Text(
                        text = lbl,
                        style = MaterialTheme.typography.labelLarge,
                        color = primaryColor,
                        letterSpacing = 0.4.sp
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                AnimatedVisibility(
                    visible = showCaptions && displayCaption.isNotEmpty(),
                    enter = fadeIn(tween(220)),
                    exit = fadeOut(tween(160))
                ) {
                    Text(
                        text = displayCaption,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Normal,
                        color = Color.White.copy(alpha = 0.92f),
                        textAlign = TextAlign.Center,
                        lineHeight = 26.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp)
                            .height(82.dp)
                    )
                }
                if (!showCaptions || displayCaption.isEmpty()) {
                    Spacer(modifier = Modifier.height(82.dp))
                }
            }

            }

            // Inline confirmation card so Call Now / Send Reply stays visible during active voice calls
            if (pendingConfirmation != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 8.dp)
                ) {
                    HumanApprovalBottomSheetContent(
                        model = HumanApprovalUiModel(
                            toolName = "",
                            title = pendingConfirmation.title,
                            recipientOrTarget = pendingConfirmation.confirmLabel,
                            payloadPreview = pendingConfirmation.detail,
                            confirmLabel = pendingConfirmation.confirmLabel,
                            isDestructive = pendingConfirmation.isDestructive
                        ),
                        onApprove = { onConfirmSensitiveAction(pendingConfirmation) },
                        onCancel = onCancelSensitiveAction
                    )
                }
            }

            // 3. Floating Liquid Glass 3-button Call Dock (Mute · CC · End)
            LiquidGlassSurface(
                shape = RoundedCornerShape(999.dp),
                shadowElevation = 14.dp,
                darkMode = true,
                tintColor = Color(0xFF0C1426).copy(alpha = 0.72f),
                modifier = Modifier.padding(bottom = 8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(22.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Surface(
                            shape = CircleShape,
                            color = if (isMuted) Color.White else Color.White.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                            modifier = Modifier
                                .size(56.dp)
                                .pressBounce {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onToggleMute()
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                    contentDescription = if (isMuted) "Unmute" else "Mute",
                                    tint = if (isMuted) Color(0xFF0F172A) else Color.White,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                        Text(
                            text = if (isMuted) "Unmute" else "Mute",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.5.sp,
                            color = Color.White.copy(alpha = 0.74f)
                        )
                    }

                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Surface(
                            shape = CircleShape,
                            color = WingedVisorTokens.FrostedSkyCyan.copy(alpha = 0.20f),
                            border = BorderStroke(1.dp, WingedVisorTokens.FrostedSkyCyan.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .size(56.dp)
                                .pressBounce {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onInterrupt()
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.GraphicEq,
                                    contentDescription = "Barge-In",
                                    tint = WingedVisorTokens.FrostedSkyCyan,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                        Text(
                            text = "Barge-In",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.5.sp,
                            color = Color.White.copy(alpha = 0.80f)
                        )
                    }

                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0xFFEF4444),
                            shadowElevation = 8.dp,
                            modifier = Modifier
                                .size(60.dp)
                                .pressBounce {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onEndCall()
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.CallEnd,
                                    contentDescription = "End Call",
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }
                        Text(
                            text = "End",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.5.sp,
                            color = Color.White.copy(alpha = 0.88f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveTimer(callStartedAtMs: Long) {
    var elapsedSec by remember(callStartedAtMs) { mutableLongStateOf(0L) }
    LaunchedEffect(callStartedAtMs) {
        if (callStartedAtMs <= 0L) return@LaunchedEffect
        while (true) {
            val elapsedMs = (System.currentTimeMillis() - callStartedAtMs).coerceAtLeast(0L)
            elapsedSec = elapsedMs / 1000L
            delay(1000L - elapsedMs % 1000L)
        }
    }
    Text(
        text = String.format(java.util.Locale.US, "%02d:%02d", elapsedSec / 60L, elapsedSec % 60L),
        fontFamily = ai.skydive.agent.ui.theme.SpaceMonoLabelFamily,
        fontSize = 11.sp,
        color = Color.White.copy(alpha = 0.70f)
    )
}

@Composable
private fun LiveCompanion(
    level: androidx.compose.runtime.State<Float>?,
    orbState: VoiceOrbState,
    isMuted: Boolean,
    characterId: String,
    onInterrupt: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val explicitProg by McpState.taskProgress.collectAsState()
    val deepStatus by companionStatus.collectAsState(null)
    val pct = explicitProg?.percent ?: deepStatus?.takeIf { it.isDeepTask }?.percent
    JarvisRobotCompanion(
        modifier = Modifier
            .size(276.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onInterrupt()
            },
        characterId = characterId,
        mode = if (isMuted) ai.skydive.agent.core.AgentMode.PAUSE else ai.skydive.agent.core.AgentMode.ACT,
        orbState = orbState,
        micRmsAmplitude = if (orbState == VoiceOrbState.LISTENING) level?.value ?: 0f else 0f,
        speakAmplitude = if (orbState == VoiceOrbState.SPEAKING) level?.value ?: 0f else 0f,
        progressPercent = pct,
        showStatusJewel = false,
        animate = true
    )
}

@Composable
private fun LiveGlow(
    level: androidx.compose.runtime.State<Float>?,
    orbState: VoiceOrbState,
    isMuted: Boolean,
    primaryColor: Color,
    secondaryColor: Color
) {
    val rawLevel = when {
        isMuted -> 0f
        orbState == VoiceOrbState.SPEAKING -> (level?.value ?: 0f).coerceIn(0f, 1f)
        orbState == VoiceOrbState.LISTENING -> (level?.value ?: 0f).coerceIn(0f, 1f)
        orbState == VoiceOrbState.THINKING -> 0.28f
        else -> 0.08f
    }
    val smoothLevel by animateFloatAsState(
        targetValue = rawLevel,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = if (orbState == VoiceOrbState.SPEAKING) Spring.StiffnessMedium else Spring.StiffnessMediumLow
        ),
        label = "live_call_level"
    )

    Spacer(Modifier.fillMaxSize().drawWithCache {
        val origin = Offset(size.width * 0.5f, size.height * 0.44f)
        val radius = size.maxDimension.coerceAtLeast(1f) * 0.50f
        val glow = Brush.radialGradient(
            colors = listOf(primaryColor.copy(alpha = 0.18f), secondaryColor.copy(alpha = 0.12f), Color.Transparent),
            center = origin, radius = radius
        )
        onDrawBehind {
            val amplitude = smoothLevel.coerceIn(0f, 1f)
            scale(1f + amplitude * 0.32f, pivot = origin) {
                drawCircle(brush = glow, center = origin, radius = radius, alpha = 0.615f + amplitude * 0.385f)
            }
        }
    })
}
