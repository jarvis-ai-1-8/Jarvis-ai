package ai.skydive.agent.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.ui.graphics.luminance
import ai.skydive.agent.core.ExplicitVaultStore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.skydive.agent.capabilities.ImageToolsHub
import ai.skydive.agent.holo.HoloImageEngine
import ai.skydive.agent.capabilities.DeviceStateSnapshot
import ai.skydive.agent.capabilities.MacroStep
import ai.skydive.agent.capabilities.SkydiveMacro
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.core.BrainProviderType
import ai.skydive.agent.core.AgentPrefs
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.viewinterop.AndroidView
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import ai.skydive.agent.brain.LocalModelManager
import ai.skydive.agent.brain.OnDeviceLiteRtBrain
import ai.skydive.agent.brain.QwenLocalHub
import ai.skydive.agent.brain.RichExplanationCard
import ai.skydive.agent.brain.RichExplanationHub
import ai.skydive.agent.overlay.HoloGlassOverlayView
import ai.skydive.agent.overlay.HoloSceneParser
import ai.skydive.agent.overlay.JarvisRobotView
import ai.skydive.agent.overlay.OverlayService
import ai.skydive.agent.service.McpState
import androidx.compose.runtime.collectAsState
import ai.skydive.agent.core.PendingConfirmation
import ai.skydive.agent.core.VoiceLanguagePref
import ai.skydive.agent.permissions.SkydivePermissionsState
import ai.skydive.agent.service.ActivityLogEntry
import ai.skydive.agent.service.ChatTimelineItem
import ai.skydive.agent.service.VoiceOrbState
import ai.skydive.agent.voice.DetectedKeyKind
import ai.skydive.agent.voice.SmartVoiceKeyHub
import ai.skydive.agent.voice.SpeakerOption
import ai.skydive.agent.ui.theme.SkydiveFontPresets
import ai.skydive.agent.ui.theme.SkydivePalettes
import ai.skydive.agent.ui.theme.SoftCoral
import ai.skydive.agent.ui.theme.SoftGreen
import ai.skydive.agent.ui.theme.WarmAmber
import ai.skydive.agent.ui.theme.pressBounce
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class HomeTab {
    VOICE,
    CHAT,
    MACROS
}

@Composable
fun JarvisRobotCompanion(
    modifier: Modifier = Modifier,
    characterId: String = AgentPrefs.DEFAULT_JARVIS_CHARACTER,
    mode: AgentMode = AgentMode.ACT,
    orbState: VoiceOrbState = VoiceOrbState.IDLE,
    micRmsAmplitude: Float = 0f,
    speakAmplitude: Float = 0f,
    progressPercent: Int? = null,
    greetingLabel: String? = null,
    showStatusJewel: Boolean = false,
    bounceTrigger: Int = 0,
    animate: Boolean = true
) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            JarvisRobotView(ctx).apply {
                setCharacter(characterId)
                setShowStatusJewel(showStatusJewel)
                updateState(mode, orbState, micRmsAmplitude, speakAmplitude)
                setProgressPercent(progressPercent)
                setAnimationActive(animate)
                if (animate && !greetingLabel.isNullOrBlank()) {
                    post { triggerGreetingWave(greetingLabel) }
                }
            }
        },
        update = { view ->
            view.setCharacter(characterId)
            view.setShowStatusJewel(showStatusJewel)
            view.updateState(mode, orbState, micRmsAmplitude, speakAmplitude)
            view.setProgressPercent(progressPercent)
            view.setAnimationActive(animate)
            if (bounceTrigger > 0 && view.tag != bounceTrigger) {
                view.tag = bounceTrigger
                view.triggerTapBounce()
                if (!greetingLabel.isNullOrBlank()) {
                    view.triggerGreetingWave(greetingLabel)
                }
            }
        },
        onRelease = { view ->
            view.setAnimationActive(false)
        }
    )
}

@Composable
private fun CharacterSelectorRow(
    selectedId: String,
    onSelect: (String) -> Unit
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        items(AgentPrefs.JARVIS_CHARACTERS) { (id, name, desc) ->
            val selected = selectedId == id
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                border = BorderStroke(
                    if (selected) 2.dp else 1.dp,
                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
                ),
                modifier = Modifier
                    .width(96.dp)
                    .pressBounce { onSelect(id) }
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp)
                ) {
                    JarvisRobotCompanion(
                        modifier = Modifier.size(62.dp),
                        characterId = id,
                        orbState = if (selected) VoiceOrbState.SPEAKING else VoiceOrbState.IDLE,
                        showStatusJewel = false,
                        animate = selected
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = name,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                    Text(
                        text = desc,
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 9.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CharacterPickerBottomSheet(
    selectedId: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Choose Your JARVIS AI",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Tap any character — it updates both the Home orb and your floating robot across all apps.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            CharacterSelectorRow(
                selectedId = selectedId,
                onSelect = { id ->
                    onSelect(id)
                }
            )
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .pressBounce(onClick = onDismiss)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "Done",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun OnboardingStepHeader(
    currentStep: Int,
    totalSteps: Int = 4,
    label: String,
    onBack: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (onBack != null) {
                    IconButton(onClick = onBack, modifier = Modifier.size(34.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                }
                Text(
                    text = "Step $currentStep of $totalSteps",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (step in 1..totalSteps) {
                val active = step <= currentStep
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            if (active) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                )
            }
        }
    }
}

/**
 * Screen 2 — Optional AntiGem Connection (Step 2 of 4)
 */
@Composable
fun ConnectScreen(
    serverRunning: Boolean,
    agentConnected: Boolean,
    setupConfigJson: String,
    copiedLabel: String?,
    characterId: String = AgentPrefs.DEFAULT_JARVIS_CHARACTER,
    onBack: (() -> Unit)? = null,
    onCopyConnectPrompt: () -> Unit,
    onCopyJsonConfig: () -> Unit,
    onContinue: () -> Unit,
    onSkip: () -> Unit = onContinue
) {
    var showDetails by remember { mutableStateOf(false) }

    val ambientTransition = rememberInfiniteTransition(label = "connect_halo")
    val haloBreath by ambientTransition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "halo_breath"
    )
    val badgeScale by animateFloatAsState(
        targetValue = if (agentConnected) 1.04f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "connected_celebration"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            OnboardingStepHeader(
                currentStep = 2,
                totalSteps = 4,
                label = "AntiGem (Optional)",
                onBack = onBack
            )

            Spacer(modifier = Modifier.height(16.dp))

            JarvisRobotCompanion(
                modifier = Modifier.size(122.dp),
                characterId = characterId,
                orbState = if (agentConnected) VoiceOrbState.SPEAKING else VoiceOrbState.IDLE,
                greetingLabel = if (agentConnected) "Connected!" else "Hello!"
            )

            Spacer(modifier = Modifier.height(20.dp))

            Text(
                text = "Connect AntiGem (Optional)",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Connect JARVIS AI to AntiGem on another device, or skip this step.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 16.dp)
            )

            Spacer(modifier = Modifier.height(26.dp))

            val pillBg by animateColorAsState(
                targetValue = if (agentConnected) SoftGreen.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant,
                label = "status_pill_bg"
            )
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = pillBg,
                border = BorderStroke(
                    1.dp,
                    if (agentConnected) SoftGreen.copy(alpha = 0.35f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                ),
                modifier = Modifier.graphicsLayer {
                    scaleX = badgeScale
                    scaleY = badgeScale
                }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .graphicsLayer {
                                if (!agentConnected && serverRunning) {
                                    scaleX = haloBreath
                                    scaleY = haloBreath
                                }
                            }
                            .clip(CircleShape)
                            .background(
                                when {
                                    agentConnected -> SoftGreen
                                    serverRunning -> WarmAmber
                                    else -> MaterialTheme.colorScheme.outline
                                }
                            )
                    )
                    Text(
                        text = when {
                            agentConnected -> "Connected & Hot!"
                            serverRunning -> "Waiting for your agent…"
                            else -> "Warming up connection…"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = if (agentConnected) SoftGreen else MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Spacer(modifier = Modifier.height(32.dp))

            val promptCopied = copiedLabel == "prompt"
            val jsonCopied = copiedLabel == "json"
            val primaryBg by animateColorAsState(
                targetValue = when {
                    agentConnected -> SoftGreen
                    promptCopied -> SoftGreen
                    else -> MaterialTheme.colorScheme.primary
                },
                label = "prompt_btn_bg"
            )
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = primaryBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .pressBounce(onClick = {
                        if (agentConnected) onContinue() else onCopyConnectPrompt()
                    })
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    val btnState = when {
                        agentConnected -> "connected"
                        promptCopied -> "copied"
                        else -> "copy"
                    }
                    AnimatedContent(
                        targetState = btnState,
                        transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) },
                        label = "prompt_copy_content"
                    ) { state ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = when (state) {
                                    "connected", "copied" -> Icons.Rounded.Check
                                    else -> Icons.Rounded.ContentCopy
                                },
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(19.dp)
                            )
                            Text(
                                text = when (state) {
                                    "connected" -> "Connected"
                                    "copied" -> "Copied!"
                                    else -> "Copy Connect Prompt"
                                },
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(visible = !agentConnected) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            1.dp,
                            if (jsonCopied) SoftGreen.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .pressBounce(onClick = onCopyJsonConfig)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            if (jsonCopied) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = SoftGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(
                                text = if (jsonCopied) "Copied!" else "Copy Config JSON",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (jsonCopied) SoftGreen else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            TextButton(onClick = { showDetails = !showDetails }) {
                Text(
                    text = if (showDetails) "Hide setup details" else "View setup details",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Icon(
                    imageVector = if (showDetails) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(visible = showDetails) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (agentConnected) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .pressBounce(onClick = onCopyConnectPrompt)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = if (promptCopied) "Copied!" else "Copy Prompt",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (promptCopied) SoftGreen else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .pressBounce(onClick = onCopyJsonConfig)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = if (jsonCopied) "Copied!" else "Copy JSON",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (jsonCopied) SoftGreen else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp)
                    ) {
                        Text(
                            text = setupConfigJson,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = if (agentConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .pressBounce(onClick = onContinue)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = if (agentConnected) "Next: Permissions" else "Continue to Permissions",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (agentConnected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            if (!agentConnected) {
                TextButton(onClick = onSkip) {
                    Text(
                        text = "Skip AntiGem (Optional)",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * Screen 2 — Effortless Permissions Setup (Step 2 of 3)
 */
@Composable
fun PermissionsScreen(
    permissions: SkydivePermissionsState,
    showBack: Boolean = false,
    showOnboardingStep: Boolean = false,
    highlightRestrictedUnlock: Boolean = false,
    onBack: () -> Unit = {},
    onRequestAccessibility: () -> Unit,
    onOpenAppInfo: () -> Unit = {},
    onRequestOverlay: () -> Unit,
    onRequestMic: () -> Unit,
    onRequestNotifications: () -> Unit,
    onContinue: () -> Unit,
    onSkip: () -> Unit = onContinue
) {
    var showRestrictedGuide by remember { mutableStateOf(false) }
    val screenControlBuild = ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL
    val app = LocalContext.current.applicationContext
    LaunchedEffect(app) {
        val character = withContext(Dispatchers.IO) { AgentPrefs.getJarvisCharacter(app) }
        JarvisRobotView.warmCharacter(app, character)
    }
    val requiredCount = if (screenControlBuild) 3 else 1
    val readyCount = requiredCount - permissions.missingCoreLabels.size
    val animatedProgress by animateFloatAsState(
        targetValue = readyCount.toFloat() / requiredCount,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow),
        label = "perm_progress"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 22.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {
            if (showOnboardingStep) {
                OnboardingStepHeader(
                    currentStep = 3,
                    totalSteps = 4,
                    label = "Permissions",
                    onBack = if (showBack) onBack else null
                )
                Spacer(modifier = Modifier.height(14.dp))
            } else {
                Spacer(modifier = Modifier.height(10.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (showBack && !showOnboardingStep) {
                        IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back",
                                tint = MaterialTheme.colorScheme.onBackground
                            )
                        }
                    }
                    Text(
                        text = "Simple Permissions",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (readyCount == requiredCount) SoftGreen.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = "$readyCount of $requiredCount ready",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (readyCount == requiredCount) SoftGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Only the essentials — no calls, SMS, contacts, or storage access needed.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(12.dp))

            LinearProgressIndicator(
                progress = { animatedProgress },
                color = SoftGreen,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                strokeCap = StrokeCap.Round,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp))
            )

            Spacer(modifier = Modifier.height(18.dp))

            if (screenControlBuild) {
                PermissionCard(
                    icon = Icons.Rounded.TouchApp,
                    title = "Screen Control (Accessibility)",
                    description = "Turn on first — lets JARVIS AI tap, scroll & control apps when you ask",
                    granted = permissions.screenControl,
                    onClick = onRequestAccessibility
                )
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU && !permissions.screenControl) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (highlightRestrictedUnlock) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        },
                        border = BorderStroke(
                            1.dp,
                            if (highlightRestrictedUnlock) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                            } else {
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.LockOpen,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = if (highlightRestrictedUnlock) {
                                        "Blocked ('Restricted setting' / 'App was denied access')?"
                                    } else {
                                        "Greyed out or blocked on Android 13–16?"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = "1. Tap Screen Control → tap JARVIS AI Screen Control once (shows 'Restricted setting' or 'App was denied access'). 2. Tap Open App Info (⋮) → top-right ⋮ → Allow restricted settings. 3. Return to Screen Control & switch ON.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(
                                    onClick = onOpenAppInfo,
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                ) {
                                    Text("Open App Info (⋮)", style = MaterialTheme.typography.labelMedium)
                                }
                                TextButton(
                                    onClick = { showRestrictedGuide = true },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                ) {
                                    Text("Full Unlock Guide →", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                PermissionCard(
                    icon = Icons.Rounded.Layers,
                    title = "Floating Overlay",
                    description = "Show the floating 3D companion & 1-tap Stop over other apps",
                    granted = permissions.floatingHelper,
                    onClick = onRequestOverlay
                )
                Spacer(modifier = Modifier.height(10.dp))
            } else {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Allow the microphone to talk with JARVIS AI. During a call, switch apps to keep your companion in a small floating window.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
            PermissionCard(
                icon = Icons.Rounded.Mic,
                title = "Microphone",
                description = "Talk to JARVIS AI for voice calls and spoken commands",
                granted = permissions.microphone,
                onClick = onRequestMic
            )
            Spacer(modifier = Modifier.height(10.dp))
            PermissionCard(
                icon = Icons.Rounded.NotificationsActive,
                title = "Notifications",
                description = "Keep live call controls and status visible in your shade",
                granted = permissions.backgroundAlert,
                onClick = onRequestNotifications
            )

            Spacer(modifier = Modifier.height(14.dp))
        }

        val ready = permissions.canContinue
        val ctaText = when {
            ready && showOnboardingStep -> "Open App"
            ready -> "Done"
            else -> {
                val next = permissions.missingCoreLabels.firstOrNull() ?: "Permissions"
                "Enable $next"
            }
        }
        val nextMissingAction: () -> Unit = when {
            screenControlBuild && !permissions.screenControl -> onRequestAccessibility
            screenControlBuild && !permissions.floatingHelper -> onRequestOverlay
            !permissions.microphone -> onRequestMic
            else -> onContinue
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .pressBounce(onClick = if (ready) onContinue else nextMissingAction)
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 16.dp)) {
                    Text(
                        text = ctaText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onPrimary,
                        maxLines = 1
                    )
                }
            }
            if (showOnboardingStep && !ready) {
                TextButton(onClick = onSkip) {
                    Text(
                        text = "Skip for now",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showRestrictedGuide && screenControlBuild) {
        RestrictedSettingsGuideDialog(
            onOpenAppInfo = onOpenAppInfo,
            onOpenTargetSettings = onRequestAccessibility,
            onDismiss = { showRestrictedGuide = false }
        )
    }
}

/**
 * Screen 1 — Google AI Studio (Gemini API) Setup (Step 1 of 4)
 * Frontend focuses exclusively on Google AI Studio / Gemini API.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceSetupScreen(
    voiceLanguage: VoiceLanguagePref,
    characterId: String = AgentPrefs.DEFAULT_JARVIS_CHARACTER,
    onSelectCharacter: (String) -> Unit = {},
    onBack: (() -> Unit)? = null,
    onComplete: (greeting: String?) -> Unit,
    onSkip: () -> Unit
) {
    val context = LocalContext.current
    val uiScope = rememberCoroutineScope()
    var keyInput by rememberSaveable { mutableStateOf("") }
    var lastAutoDetectedKey by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var statusError by remember { mutableStateOf(false) }

    var showSpeakerPicker by remember { mutableStateOf(false) }
    var pickerKind by remember { mutableStateOf(DetectedKeyKind.GEMINI) }
    var pickerKey by remember { mutableStateOf("") }
    var pickerSpeakers by remember { mutableStateOf<List<SpeakerOption>>(emptyList()) }

    fun triggerConnect(rawInput: String, manualTap: Boolean) {
        val cleaned = SmartVoiceKeyHub.cleanPastedKey(rawInput)
        if (cleaned.isEmpty()) {
            if (manualTap) {
                statusError = true
                statusText = "Paste a Google AI Studio (Gemini) API key (AIza… or AQ.…) first."
            }
            return
        }
        if (busy) return
        val detected = SmartVoiceKeyHub.detectProvider(cleaned)
        if (detected != DetectedKeyKind.GEMINI) {
            if (manualTap) {
                statusError = true
                statusText = "Please paste a Google AI Studio (Gemini) API key starting with AIza… or AQ.…."
            }
            return
        }
        if (!manualTap && cleaned == lastAutoDetectedKey) return

        lastAutoDetectedKey = cleaned
        busy = true
        statusError = false
        statusText = "Connecting to Google AI Studio — loading Gemini voices…"
        uiScope.launch {
            val res = withContext(Dispatchers.IO) {
                SmartVoiceKeyHub.verifyAndLoadSpeakers(context, cleaned)
            }
            busy = false
            statusError = !res.ok
            if (res.ok) {
                // Keep Google AI Studio / Gemini as primary active frontend provider
                AgentPrefs.setCartesiaEnabled(context, false)
                AgentPrefs.setActiveVoiceProvider(context, "gemini")
                val geminiVoices = res.speakers.ifEmpty { SmartVoiceKeyHub.GEMINI_SPEAKERS }
                statusText = "Google AI Studio connected! Pick your Gemini voice."
                pickerKind = DetectedKeyKind.GEMINI
                pickerKey = cleaned
                pickerSpeakers = geminiVoices
                showSpeakerPicker = true
            } else {
                statusText = res.message
            }
        }
    }

    LaunchedEffect(keyInput) {
        val cleaned = SmartVoiceKeyHub.cleanPastedKey(keyInput)
        if (SmartVoiceKeyHub.detectProvider(cleaned) == DetectedKeyKind.GEMINI && cleaned != lastAutoDetectedKey) {
            triggerConnect(cleaned, manualTap = false)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            OnboardingStepHeader(
                currentStep = 1,
                totalSteps = 4,
                label = "API Setup",
                onBack = onBack
            )

            Spacer(modifier = Modifier.height(26.dp))

            JarvisRobotCompanion(
                modifier = Modifier.size(118.dp),
                characterId = characterId,
                orbState = if (busy) VoiceOrbState.THINKING else VoiceOrbState.IDLE,
                greetingLabel = "Hi!"
            )

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = "Google AI Studio API",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Add your free Google AI Studio (Gemini) API key to power Gemini intelligence, live voice, and natural speech.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 8.dp)
            )

            Spacer(modifier = Modifier.height(24.dp))

            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it },
                        label = { Text("Google AI Studio (Gemini) API key") },
                        placeholder = { Text("AIza… or AQ.…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { triggerConnect(keyInput, manualTap = true) })
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.pressBounce {
                                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                if (clipText.isNotBlank()) {
                                    keyInput = clipText
                                    triggerConnect(clipText, manualTap = true)
                                } else {
                                    statusError = true
                                    statusText = "Clipboard is empty — copy your Gemini key first."
                                }
                            }
                        ) {
                            Text(
                                text = "Paste key",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.pressBounce {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            }
                        ) {
                            Text(
                                text = "Get Gemini API key",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                            )
                        }
                    }

                    statusText?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (statusError) SoftCoral else SoftGreen
                        )
                    }

                    Text(
                        text = "One free key from Google AI Studio unlocks Gemini Live calls, chat, and 30 Gemini voices — no card required.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = "Choose Your JARVIS AI",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(8.dp))
            CharacterSelectorRow(
                selectedId = characterId,
                onSelect = onSelectCharacter
            )
            Spacer(modifier = Modifier.height(12.dp))
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .pressBounce { triggerConnect(keyInput, manualTap = true) }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = if (busy) "Connecting to Google AI Studio…" else "Connect Gemini API",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
            TextButton(onClick = onSkip) {
                Text(
                    text = "Skip for now",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (showSpeakerPicker && pickerSpeakers.isNotEmpty()) {
        SpeakerPickerBottomSheet(
            pickerKind = pickerKind,
            pickerKey = pickerKey,
            pickerSpeakers = pickerSpeakers,
            voiceLanguage = voiceLanguage,
            onDismiss = { showSpeakerPicker = false },
            onConfirmed = { chosen, greeting ->
                showSpeakerPicker = false
                keyInput = ""
                lastAutoDetectedKey = ""
                onComplete(greeting)
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeakerPickerBottomSheet(
    pickerKind: DetectedKeyKind,
    pickerKey: String,
    pickerSpeakers: List<SpeakerOption>,
    voiceLanguage: VoiceLanguagePref,
    onDismiss: () -> Unit,
    onConfirmed: (SpeakerOption, String) -> Unit
) {
    val context = LocalContext.current
    val uiScope = rememberCoroutineScope()
    val pickerSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pickerSearch by remember(pickerKey, pickerKind) { mutableStateOf("") }
    var pickerFilterTag by remember(pickerKey, pickerKind) { mutableStateOf("All") }
    var previewingSpeakerId by remember(pickerKey, pickerKind) { mutableStateOf<String?>(null) }
    var pickerError by remember(pickerKey, pickerKind) { mutableStateOf<String?>(null) }
    var speedChoice by remember(pickerKey, pickerKind) { mutableStateOf(AgentPrefs.getCartesiaSpeed(context)) }
    var volumeChoice by remember(pickerKey, pickerKind) { mutableStateOf(AgentPrefs.getCartesiaVolume(context)) }
    var pickerSelected by remember(pickerSpeakers) {
        val existingId = AgentPrefs.getGeminiVoiceName(context)
        mutableStateOf(pickerSpeakers.firstOrNull { it.id == existingId } ?: pickerSpeakers.first())
    }
    val customSpeakerMatch: SpeakerOption? = null

    val availableTags = remember(pickerSpeakers) {
        val tags = mutableListOf("All")
        if (pickerSpeakers.any { it.tag.equals("Hindi", ignoreCase = true) }) tags.add("Hindi")
        if (pickerSpeakers.any { it.tag.equals("English", ignoreCase = true) }) tags.add("English")
        if (pickerSpeakers.any { it.gender.equals("Female", ignoreCase = true) }) tags.add("Female")
        if (pickerSpeakers.any { it.gender.equals("Male", ignoreCase = true) }) tags.add("Male")
        pickerSpeakers.map { it.tag }.filter { it.isNotBlank() }.distinct().forEach { t ->
            if (t !in tags && tags.size < 9) tags.add(t)
        }
        tags
    }
    val filteredSpeakers = remember(pickerSpeakers, pickerSearch, pickerFilterTag, customSpeakerMatch) {
        val q = pickerSearch.trim().lowercase(Locale.US)
        val base = pickerSpeakers.filter { sp ->
            val matchesTag = when {
                pickerFilterTag == "All" -> true
                pickerFilterTag.equals("Female", ignoreCase = true) || pickerFilterTag.equals("Male", ignoreCase = true) ->
                    sp.gender.equals(pickerFilterTag, ignoreCase = true)
                else -> sp.tag.equals(pickerFilterTag, ignoreCase = true)
            }
            val matchesQuery = q.isEmpty() ||
                sp.name.lowercase(Locale.US).contains(q) ||
                sp.description.lowercase(Locale.US).contains(q) ||
                sp.tag.lowercase(Locale.US).contains(q) ||
                sp.gender.lowercase(Locale.US).contains(q) ||
                sp.id.lowercase(Locale.US).contains(q)
            matchesTag && matchesQuery
        }
        if (customSpeakerMatch != null && base.none { it.id.equals(customSpeakerMatch.id, ignoreCase = true) }) {
            listOf(customSpeakerMatch) + base
        } else base
    }

    ModalBottomSheet(
        onDismissRequest = {
            SmartVoiceKeyHub.stopPreview()
            previewingSpeakerId = null
            onDismiss()
        },
        sheetState = pickerSheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Choose Your ${pickerKind.label} Voice",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "${pickerSpeakers.size} speakers ready — preview any speaker, then confirm to auto-setup everything.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedTextField(
                value = pickerSearch,
                onValueChange = { pickerSearch = it },
                label = { Text("Search Gemini voice (Zephyr, Kore, warm…)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(availableTags) { tag ->
                    val active = pickerFilterTag == tag
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.pressBounce { pickerFilterTag = tag }
                    ) {
                        Text(
                            text = tag,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            pickerError?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = SoftCoral
                )
            }

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(300.dp)
            ) {
                items(filteredSpeakers, key = { it.id }) { sp ->
                    val isSelected = pickerSelected.id == sp.id
                    val isPreviewing = previewingSpeakerId == sp.id
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        border = BorderStroke(
                            1.5.dp,
                            if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .pressBounce { pickerSelected = sp }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = sp.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = MaterialTheme.colorScheme.surface
                                    ) {
                                        Text(
                                            text = sp.tag,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = sp.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (isPreviewing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                                modifier = Modifier.pressBounce {
                                    pickerSelected = sp
                                    pickerError = null
                                    if (isPreviewing) {
                                        SmartVoiceKeyHub.stopPreview()
                                        previewingSpeakerId = null
                                        return@pressBounce
                                    }
                                    previewingSpeakerId = sp.id
                                    val sample = if (voiceLanguage == VoiceLanguagePref.HI_IN) {
                                        "नमस्ते! मैं ${sp.name} हूँ, क्या मैं ऐसे बोलूँ?"
                                    } else {
                                        "Hi! I'm ${sp.name}. How does this sound?"
                                    }
                                    uiScope.launch {
                                        val (wav, err) = withContext(Dispatchers.IO) {
                                            SmartVoiceKeyHub.synthesizePreviewToFile(
                                                context = context,
                                                apiKey = pickerKey,
                                                speaker = sp,
                                                sampleText = sample,
                                                languageTag = voiceLanguage.wireValue,
                                                speed = speedChoice,
                                                volume = volumeChoice
                                            )
                                        }
                                        if (wav != null) {
                                            SmartVoiceKeyHub.playPreviewFileOnMain(wav) {
                                                if (previewingSpeakerId == sp.id) previewingSpeakerId = null
                                            }
                                        } else {
                                            previewingSpeakerId = null
                                            pickerError = err ?: "Couldn't preview this voice."
                                        }
                                    }
                                }
                            ) {
                                Text(
                                    text = if (isPreviewing) "Playing…" else "▶ Preview",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isPreviewing) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }

            val chosen = filteredSpeakers.firstOrNull { it.id == pickerSelected.id }
                ?: filteredSpeakers.firstOrNull()
                ?: pickerSpeakers.first()
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .pressBounce {
                        SmartVoiceKeyHub.stopPreview()
                        previewingSpeakerId = null
                        SmartVoiceKeyHub.applyAndActivateSelection(context, pickerKey, chosen)
                        val greeting = if (voiceLanguage == VoiceLanguagePref.HI_IN) {
                            "सेट हो गया! अब मैं ${chosen.name} की आवाज़ में बोल रहा हूँ।"
                        } else {
                            "All set! I'm using ${chosen.name} now."
                        }
                        onConfirmed(chosen, greeting)
                    }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "Confirm & Use ${chosen.name}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun PermissionCard(
    icon: ImageVector,
    title: String,
    description: String,
    granted: Boolean,
    onClick: () -> Unit
) {
    val borderColor by animateColorAsState(
        targetValue = if (granted) SoftGreen.copy(alpha = 0.42f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
        label = "perm_border"
    )
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .pressBounce(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (granted) SoftGreen.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.size(42.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (granted) SoftGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(21.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (granted) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Ready",
                    tint = SoftGreen,
                    modifier = Modifier.size(24.dp)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .border(1.5.dp, MaterialTheme.colorScheme.outline, CircleShape)
                )
            }
        }
    }
}

/**
 * Screen 3 — Connected Home (Living Voice Orb + Direct Chat + Macro Studio + 3-Way Mode Dock)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectedHomeScreen(
    orbState: VoiceOrbState,
    caption: String,
    mode: AgentMode,
    voiceLanguage: VoiceLanguagePref,
    characterId: String = AgentPrefs.DEFAULT_JARVIS_CHARACTER,
    onSelectCharacter: (String) -> Unit = {},
    autoSkipAds: Boolean = true,
    brainLive: Boolean = false,
    serverRunning: Boolean,
    agentConnected: Boolean,
    serverPort: Int = AgentPrefs.DEFAULT_PORT,
    activeListeners: Int = 0,
    lastLatencyMs: Long = 0L,
    lastServerError: String? = null,
    adsSkippedCount: Int = 0,
    deviceState: DeviceStateSnapshot? = null,
    macros: List<SkydiveMacro> = emptyList(),
    forceVoiceTabSignal: Int = 0,
    setupConfigJson: String,
    copiedLabel: String?,
    permissions: SkydivePermissionsState,
    chatMessages: List<ChatTimelineItem>,
    activity: List<ActivityLogEntry>,
    pendingConfirmation: PendingConfirmation?,
    onToggleOrb: () -> Unit,
    onStartLiveCall: () -> Unit = onToggleOrb,
    onFloatCall: () -> Unit,
    onEndLiveCall: () -> Unit = {},
    onToggleCallMute: () -> Unit = {},
    onInterruptLiveCall: () -> Unit = onToggleOrb,
    onLeaveVoiceTab: () -> Unit = {},
    onQuickVoiceChip: (String) -> Unit,
    onWindowQuickAction: (String) -> Unit = {},
    onToggleFlashlight: () -> Unit = {},
    onQuickScreenOcr: () -> Unit = {},
    onRunMacro: (String) -> Unit = {},
    onSaveMacro: (String, String, List<String>, List<MacroStep>) -> Unit = { _, _, _, _ -> },
    onDeleteMacro: (String) -> Unit = {},
    onSendChatMessage: (String) -> Unit,
    onClearChat: () -> Unit = {},
    onSelectMode: (AgentMode) -> Unit,
    onSelectVoiceLanguage: (VoiceLanguagePref) -> Unit,
    onTestCartesiaVoice: (String) -> Unit = {},
    onToggleAutoSkipAds: (Boolean) -> Unit = {},
    onToggleConnection: () -> Unit,
    onRestartConnection: () -> Unit = {},
    onSetPort: (Int) -> Unit = {},
    onRotateToken: () -> Unit = {},
    onCopyConnectPrompt: () -> Unit,
    onCopyJsonConfig: () -> Unit,
    themePreference: String = "system",
    colorPaletteId: String = AgentPrefs.DEFAULT_COLOR_PALETTE,
    fontPresetId: String = AgentPrefs.DEFAULT_FONT_PRESET,
    onSelectColorPalette: (String) -> Unit = {},
    onSelectFontPreset: (String) -> Unit = {},
    onToggleTheme: () -> Unit = {},
    onCopyAntiGemScript: () -> Unit = {},
    onClearActivity: () -> Unit,
    onOpenPermissions: () -> Unit,
    onRequestPermissionMic: () -> Unit = {},
    onRequestPermissionScreen: () -> Unit = {},
    onRequestPermissionOverlay: () -> Unit = {},
    onRequestPermissionNotifications: () -> Unit = {},
    onRequestPermissionUnlockScreen: () -> Unit = {},
    availableUpdate: ai.skydive.agent.core.AppUpdateInfo? = null,
    onDownloadUpdate: (ai.skydive.agent.core.AppUpdateInfo) -> Unit = {},
    onDismissUpdate: (ai.skydive.agent.core.AppUpdateInfo) -> Unit = {},
    onCheckForUpdates: ((ai.skydive.agent.core.AppUpdateInfo?) -> Unit) -> Unit = { it(null) },
    onConfirmSensitiveAction: (PendingConfirmation) -> Unit,
    onCancelSensitiveAction: () -> Unit
) {
    val context = LocalContext.current
    val uiScope = rememberCoroutineScope()
    var userNameInput by remember { mutableStateOf(AgentPrefs.getUserName(context)) }
    var ownerRoleInput by remember { mutableStateOf(AgentPrefs.getOwnerRole(context)) }
    var customInstructionsInput by remember { mutableStateOf(AgentPrefs.getCustomInstructions(context)) }
    var selectedBrainProvider by remember { mutableStateOf(AgentPrefs.getBrainProvider(context)) }
    var brainApiKeyInput by remember { mutableStateOf(AgentPrefs.getBrainApiKey(context)) }
    var localLlmUrlInput by remember { mutableStateOf(AgentPrefs.getLocalLlmUrl(context)) }
    var smartKeyInput by remember { mutableStateOf("") }
    var lastAutoDetectedKey by remember { mutableStateOf("") }
    var smartKeyBusy by remember { mutableStateOf(false) }
    var smartKeyStatus by remember { mutableStateOf<String?>(null) }
    var activeVoiceBadge by remember { mutableStateOf(AgentPrefs.frontendVoiceSummary(context)) }
    var expandAdvancedBrain by remember { mutableStateOf(false) }
    var expandAdvancedConnection by remember { mutableStateOf(false) }
    var showSpeakerPicker by remember { mutableStateOf(false) }
    var pickerKind by remember { mutableStateOf(DetectedKeyKind.GEMINI) }
    var pickerKey by remember { mutableStateOf("") }
    var pickerSpeakers by remember { mutableStateOf<List<SpeakerOption>>(emptyList()) }
    var pickerSearch by remember { mutableStateOf("") }
    var pickerFilterTag by remember { mutableStateOf("All") }
    var pickerSelected by remember { mutableStateOf<SpeakerOption?>(null) }
    var previewingSpeakerId by remember { mutableStateOf<String?>(null) }
    var pickerError by remember { mutableStateOf<String?>(null) }
    var portInput by remember(serverPort) { mutableStateOf(serverPort.toString()) }
    val isInLiveCall by McpState.isInLiveCall.collectAsState()
    // Stop the covered Home scene once the incoming call has faded in.
    var callCoversHome by remember { mutableStateOf(isInLiveCall) }
    LaunchedEffect(isInLiveCall) {
        if (isInLiveCall) delay(240L)
        callCoversHome = isInLiveCall
    }
    var activeTabName by rememberSaveable { mutableStateOf(HomeTab.VOICE.name) }
    val activeTab = HomeTab.valueOf(activeTabName)
    val activeHoloDossier by McpState.holoDossier.collectAsState()
    val adaptiveBrief = activeHoloDossier?.brief?.takeIf { it.presentable }
    var draftText by rememberSaveable { mutableStateOf("") }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showCharacterPicker by remember { mutableStateOf(false) }
    var showQuickToolsSheet by remember { mutableStateOf(false) }
    var showMacrosSheet by remember { mutableStateOf(false) }
    var showAutomationStudioSheet by remember { mutableStateOf(false) }
    var expandHistory by remember { mutableStateOf(false) }
    var expandRawJson by remember { mutableStateOf(false) }

    LaunchedEffect(forceVoiceTabSignal) {
        if (forceVoiceTabSignal > 0) {
            activeTabName = HomeTab.VOICE.name
        }
    }

    val displayedLesson by ai.skydive.agent.education.VisualLessonState.lesson.collectAsState()
    LaunchedEffect(displayedLesson?.id, isInLiveCall) {
        if (displayedLesson != null && !isInLiveCall) activeTabName = HomeTab.CHAT.name
    }

    val voiceHintChips = remember {
        listOf("Who is Elon Musk?", "Open YouTube", "Hi JARVIS AI!")
    }
    val chatStarterChips = remember {
        listOf("Who is Elon Musk?", "Explain black holes", "Hi JARVIS AI!")
    }

    val isDarkStudio = MaterialTheme.colorScheme.background.luminance() < 0.45f
    LiquidAuroraStudioBackdrop(
        modifier = Modifier.fillMaxSize(),
        darkMode = isDarkStudio
    ) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        // Liquid Glass Studio top bar: frosted Assistant | Chat pill + Quick Tools + status jewel + Settings
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            LiquidGlassSurface(
                shape = RoundedCornerShape(999.dp),
                shadowElevation = 6.dp,
                darkMode = isDarkStudio
            ) {
                Row(
                    modifier = Modifier.padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    listOf(
                        HomeTab.VOICE to "Assistant",
                        HomeTab.CHAT to "Chat"
                    ).forEach { (tab, label) ->
                        val selected = activeTab == tab
                        val tabBg by animateColorAsState(
                            targetValue = if (selected) {
                                if (isDarkStudio) Color.White.copy(alpha = 0.14f) else Color.White
                            } else {
                                Color.Transparent
                            },
                            label = "tab_bg"
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = tabBg,
                            shadowElevation = if (selected && !isDarkStudio) 2.dp else 0.dp,
                            modifier = Modifier.pressBounce {
                                if (tab != HomeTab.VOICE && activeTab == HomeTab.VOICE) {
                                    onLeaveVoiceTab()
                                }
                                activeTabName = tab.name
                            }
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp)
                            )
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val jewelColor = if (brainLive && serverRunning) Color(0xFF259969) else Color(0xFFCA5858)
                LiquidGlassSurface(
                    shape = CircleShape,
                    shadowElevation = 4.dp,
                    darkMode = isDarkStudio,
                    modifier = Modifier
                        .size(40.dp)
                        .pressBounce { showQuickToolsSheet = true }
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = Icons.Rounded.GridView,
                            contentDescription = "Quick Tools",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }

                Box(contentAlignment = Alignment.TopEnd) {
                    LiquidGlassSurface(
                        shape = CircleShape,
                        shadowElevation = 4.dp,
                        darkMode = isDarkStudio,
                        modifier = Modifier
                            .size(40.dp)
                            .pressBounce { showSettingsSheet = true }
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = "Settings",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .padding(2.dp)
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(if (isDarkStudio) Color(0xFF070A12) else Color.White)
                            .padding(1.5.dp)
                            .clip(CircleShape)
                            .background(jewelColor)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (availableUpdate != null && !isInLiveCall) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Update ${availableUpdate.versionTag} available",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        if (availableUpdate.summary.isNotBlank()) {
                            Text(
                                text = availableUpdate.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.pressBounce { onDownloadUpdate(availableUpdate) }
                    ) {
                        Text(
                            text = "Update",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                    IconButton(
                        onClick = { onDismissUpdate(availableUpdate) },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Dismiss update",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        if (adaptiveBrief == null && !isInLiveCall) TaskProgress()
        var pendingAiAction by remember { mutableStateOf<(() -> Unit)?>(null) }
        fun runWithAiConsent(action: () -> Unit) {
            if (AgentPrefs.isAiConsentAccepted(context)) {
                action()
            } else {
                pendingAiAction = action
            }
        }
        pendingAiAction?.let { pending ->
            AiPrivacyConsentDialog(
                onAccept = {
                    AgentPrefs.setAiConsentAccepted(context, true)
                    val go = pending
                    pendingAiAction = null
                    go()
                },
                onDismiss = { pendingAiAction = null }
            )
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AnimatedContent(
                targetState = activeTab,
                transitionSpec = {
                    (fadeIn(tween(220)) + scaleIn(initialScale = 0.985f, animationSpec = tween(220))) togetherWith
                        (fadeOut(tween(150)) + scaleOut(targetScale = 0.985f, animationSpec = tween(150)))
                },
                label = "home_tab_switch"
            ) { tab ->
            when (tab) {
                HomeTab.VOICE -> if (adaptiveBrief != null && !isInLiveCall) {
                    ai.skydive.agent.overlay.BriefingPanel(adaptiveBrief,isDarkStudio,Modifier.fillMaxSize())
                } else if (!callCoversHome || !isInLiveCall) LivingVoiceOrbPanel(
                    orbState = orbState,
                    caption = caption,
                    brainLive = brainLive,
                    agentConnected = agentConnected,
                    isPaused = mode == AgentMode.PAUSE,
                    motionEnabled = !isInLiveCall && !showSettingsSheet && !showCharacterPicker &&
                        !showQuickToolsSheet && !showMacrosSheet && !showAutomationStudioSheet &&
                        !showSpeakerPicker && pendingAiAction == null,
                    agentMode = mode,
                    characterId = characterId,
                    activity = activity,
                    onToggleOrb = { runWithAiConsent(onStartLiveCall) },
                    onInterrupt = onInterruptLiveCall,
                    onStopSession = onEndLiveCall,
                    onQuickChip = { chip -> runWithAiConsent { onQuickVoiceChip(chip) } },
                    onQuickScreenOcr = onQuickScreenOcr,
                    onOpenQuickTools = { showQuickToolsSheet = true },
                    onOpenMacros = { showMacrosSheet = true },
                    onOpenSettings = { showSettingsSheet = true },
                    onSelectCharacter = onSelectCharacter
                )

                HomeTab.CHAT -> DirectChatPanel(
                    messages = chatMessages,
                    quickChips = chatStarterChips,
                    draftText = draftText,
                    isThinking = orbState == VoiceOrbState.THINKING,
                    onDraftChange = { draftText = it },
                    onClearChat = onClearChat,
                    onReadAloud = { text -> onTestCartesiaVoice(text) },
                    onSend = { msg ->
                        if (msg.isNotBlank()) {
                            val trimmed = msg.trim()
                            runWithAiConsent {
                                onSendChatMessage(trimmed)
                                draftText = ""
                            }
                        }
                    }
                )

                HomeTab.MACROS -> MacroStudioPanel(
                    macros = macros,
                    onRunMacro = onRunMacro,
                    onSaveMacro = onSaveMacro,
                    onDeleteMacro = onDeleteMacro
                )
            }
            }
        }
    }

    // In-App Transparent Holographic Glassmorph HUD Overlay — strictly shown ONLY while app is in foreground
    // so it never doubles up with OverlayService's system-wide window during screenshots/shade/app switch!
    val appInForeground by McpState.appInForeground.collectAsState()
    if (activeHoloDossier != null && activeHoloDossier?.brief == null && appInForeground && !isInLiveCall) {
        Box(modifier = Modifier.fillMaxSize()) {
            AndroidView(
                factory = { ctx ->
                    HoloGlassOverlayView(ctx).apply {
                        onClose = { McpState.clearHoloDossier() }
                        onStopExplanation = { McpState.stopAllSpeechAndHud() }
                        onBeatChanged = { _, beat ->
                            if (beat.say.isNotBlank()) McpState.setCaption(beat.say)
                        }
                        onSpeakBeat = { sayText ->
                            McpState.speakFastOnly(sayText)
                        }
                        setDossier(activeHoloDossier)
                    }
                },
                update = { view ->
                    view.setDossier(activeHoloDossier)
                },
                onRelease = { view ->
                    view.stopAll()
                },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
    } // end root Box

    // Compose only the selected section. Opening Settings must not load every model and history panel.
    if (showSettingsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var page by remember { mutableStateOf<PrefPage?>(null) }
        var query by remember { mutableStateOf("") }
        val indexScroll = rememberScrollState()
        val sectionScroll = androidx.compose.runtime.key(page) { rememberScrollState() }
        val settingsScroll = if (page == null) indexScroll else sectionScroll
        val status = mcpLabel(serverRunning, brainLive, agentConnected, lastServerError)
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            androidx.activity.compose.BackHandler(enabled = page != null) { page = null }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (page != null) {
                    IconButton(onClick = { page = null }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to settings")
                    }
                }
                Text(page?.title ?: "Settings", modifier = Modifier.weight(1f).padding(start = 8.dp),
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = { showSettingsSheet = false }) {
                    Icon(Icons.Rounded.Close, "Close settings")
                }
            }
            if (page == null) SearchSettingsField(query) { query = it }
            LaunchedEffect(query) { indexScroll.scrollTo(0) }
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(settingsScroll)
                    .padding(horizontal = 18.dp, vertical = 10.dp).navigationBarsPadding().imePadding(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (page == null) SettingsIndex(query, { query = it }, status) { page = it }
                if (page == PrefPage.GUIDE) JarvisQuickGuide(
                    link = { page = PrefPage.MCP }, access = { page = PrefPage.ACCESS },
                    memory = { page = PrefPage.MEMORY }
                )
                // Card 1: Connect AntiGem (optional)
                if (page == PrefPage.MCP) {
                var directHttpInput by remember { mutableStateOf(ai.skydive.agent.mcp.AntiGemSuperBridge.getDirectHttpUrl(context)) }
                var directHttpSaved by remember { mutableStateOf(false) }
                var listenerCopied by remember { mutableStateOf(false) }
                        var copied by remember(serverPort,serverRunning) { mutableStateOf(false) }
                        LaunchedEffect(copiedLabel) { if(copiedLabel=="prompt") copied=true }
                        LinkGuide(serverRunning,brainLive,status,lastServerError,copied,onToggleConnection,onCopyConnectPrompt)
                        TextButton(
                            onClick = { expandAdvancedConnection = !expandAdvancedConnection },
                            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)
                        ) {
                            Text(
                                text = if (expandAdvancedConnection) "Hide connection options" else "Advanced connection settings",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        AnimatedVisibility(visible = expandAdvancedConnection) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "Local endpoint: 127.0.0.1:$serverPort" +
                                        if (serverRunning && lastLatencyMs > 0L) " · ${lastLatencyMs}ms" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedTextField(
                                        value = portInput,
                                        onValueChange = { raw -> portInput = raw.filter { it.isDigit() }.take(5) },
                                        label = { Text("Port (auto-switches if busy)") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    val parsedPort = portInput.toIntOrNull()
                                    val portValid = parsedPort != null && parsedPort in 1024..65535
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = if (portValid) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                        modifier = Modifier.pressBounce {
                                            if (parsedPort != null && parsedPort in 1024..65535) onSetPort(parsedPort)
                                        }
                                    ) {
                                        Text(
                                            text = "Apply",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (portValid) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp)
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        modifier = Modifier.weight(1f).pressBounce(onClick = onRestartConnection)
                                    ) {
                                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 10.dp)) {
                                            Text("Restart", style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (serverRunning) SoftCoral.copy(alpha = 0.14f) else SoftGreen.copy(alpha = 0.14f),
                                        modifier = Modifier.weight(1f).pressBounce(onClick = onToggleConnection)
                                    ) {
                                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 10.dp)) {
                                            Text(
                                                text = if (serverRunning) "Stop" else "Start",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (serverRunning) SoftCoral else SoftGreen
                                            )
                                        }
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.fillMaxWidth().pressBounce(onClick = onCopyAntiGemScript)
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                        Text(
                                            text = if (copiedLabel == "antigem_script") "Copied 1-Tap Script!" else "Copy setup script",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier.fillMaxWidth().pressBounce {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                        cm.setPrimaryClip(android.content.ClipData.newPlainText("AntiGem Listener", "python3 antigem_live_listener.py"))
                                        listenerCopied = true
                                    }
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                        Text(
                                            text = if (listenerCopied) "Copied: python3 antigem_live_listener.py ✓" else "Copy listener command",
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedTextField(
                                        value = directHttpInput,
                                        onValueChange = {
                                            directHttpInput = it
                                            directHttpSaved = false
                                        },
                                        label = { Text("Direct AntiGem HTTP (127.0.0.1:8765 / https)") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = if (directHttpSaved) SoftGreen.copy(alpha = 0.2f) else MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.pressBounce {
                                            ai.skydive.agent.mcp.AntiGemSuperBridge.setDirectHttpUrl(context, directHttpInput)
                                            directHttpSaved = true
                                        }
                                    ) {
                                        Text(
                                            text = if (directHttpSaved) "Saved" else "Save",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (directHttpSaved) SoftGreen else MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp)
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        modifier = Modifier.weight(1f).pressBounce(onClick = onCopyJsonConfig)
                                    ) {
                                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 10.dp)) {
                                            Text(if (copiedLabel == "json") "Copied!" else "Copy JSON", style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        modifier = Modifier.weight(1f).pressBounce(onClick = onRotateToken)
                                    ) {
                                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 10.dp)) {
                                            Text("New Access Key", style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
                                TextButton(onClick = { expandRawJson = !expandRawJson }) {
                                    Text(if (expandRawJson) "Hide raw config" else "View raw JSON config")
                                }
                                AnimatedVisibility(visible = expandRawJson) {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = setupConfigJson,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            modifier = Modifier.padding(12.dp)
                                        )
                                    }
                                }
                            }
                        }
                    } // end MCP card
                    // Card 2: Gemini API Key & Smart Voice
                if (page == PrefPage.AI) {
                // Shared background helper that cleans, detects & verifies Google AI Studio (Gemini API) keys
                fun triggerSmartVoiceConnect(rawKeyInput: String, manualTap: Boolean) {
                    val cleaned = SmartVoiceKeyHub.cleanPastedKey(rawKeyInput)
                    if (cleaned.isEmpty()) {
                        if (manualTap) {
                            smartKeyStatus = "Paste a Google AI Studio (Gemini) API key first."
                        }
                        return
                    }
                    if (smartKeyBusy) return
                    val detected = SmartVoiceKeyHub.detectProvider(cleaned)
                    if (detected != DetectedKeyKind.GEMINI) {
                        if (manualTap) {
                            smartKeyStatus = "Please paste a Google AI Studio (Gemini) key (AIza… or AQ.…)."
                        }
                        return
                    }
                    if (!manualTap && cleaned == lastAutoDetectedKey) return

                    lastAutoDetectedKey = cleaned
                    smartKeyBusy = true
                    smartKeyStatus = "Connecting to Google AI Studio…"
                    uiScope.launch {
                        val res = withContext(Dispatchers.IO) {
                            SmartVoiceKeyHub.verifyAndLoadSpeakers(context, cleaned)
                        }
                        smartKeyBusy = false
                        if (res.ok) {
                            AgentPrefs.setCartesiaEnabled(context, false)
                            AgentPrefs.setActiveVoiceProvider(context, "gemini")
                            val geminiSpeakers = res.speakers.ifEmpty { SmartVoiceKeyHub.GEMINI_SPEAKERS }
                            pickerKind = DetectedKeyKind.GEMINI
                            pickerKey = cleaned
                            pickerSpeakers = geminiSpeakers
                            pickerSearch = ""
                            pickerFilterTag = "All"
                            pickerError = null
                            val existingId = AgentPrefs.getGeminiVoiceName(context)
                            pickerSelected = geminiSpeakers.firstOrNull { it.id == existingId } ?: geminiSpeakers.first()
                            smartKeyStatus = "Google AI Studio connected! Pick your Gemini voice."
                            showSpeakerPicker = true
                            selectedBrainProvider = AgentPrefs.getBrainProvider(context)
                            brainApiKeyInput = AgentPrefs.getBrainApiKey(context)
                            activeVoiceBadge = AgentPrefs.frontendVoiceSummary(context)
                        } else {
                            smartKeyStatus = res.message
                        }
                    }
                }

                // Auto-connect silently the moment a valid Google AI Studio key is pasted
                LaunchedEffect(smartKeyInput) {
                    val cleaned = SmartVoiceKeyHub.cleanPastedKey(smartKeyInput)
                    if (SmartVoiceKeyHub.detectProvider(cleaned) == DetectedKeyKind.GEMINI && cleaned != lastAutoDetectedKey) {
                        triggerSmartVoiceConnect(cleaned, manualTap = false)
                    }
                }

                // CARD 2 — Google AI Studio (Gemini API)
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    border = BorderStroke(
                        1.dp,
                        if (!activeVoiceBadge.startsWith("Offline")) SoftGreen.copy(alpha = 0.45f)
                        else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(if (activeVoiceBadge.startsWith("Offline")) MaterialTheme.colorScheme.outline else SoftGreen)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Gemini API key", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = if (activeVoiceBadge.startsWith("Offline")) {
                                        "Offline HD Voice · free, always ready"
                                    } else {
                                        "Active · $activeVoiceBadge ✓"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (activeVoiceBadge.startsWith("Offline")) MaterialTheme.colorScheme.onSurfaceVariant else SoftGreen
                                )
                            }
                        }

                        OutlinedTextField(
                            value = smartKeyInput,
                            onValueChange = { raw ->
                                smartKeyInput = raw
                                if (raw.isBlank()) {
                                    lastAutoDetectedKey = ""
                                    smartKeyStatus = null
                                }
                            },
                            label = { Text("Google AI Studio (Gemini) API key") },
                            placeholder = { Text("AIza… or AQ.…") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.pressBounce {
                                    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                    val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                    if (clipText.isNotBlank()) {
                                        smartKeyInput = clipText
                                        triggerSmartVoiceConnect(clipText, manualTap = true)
                                    } else {
                                        smartKeyStatus = "Clipboard is empty — copy your Gemini key first."
                                    }
                                }
                            ) {
                                Text(
                                    text = "Paste key",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)),
                                modifier = Modifier.pressBounce {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                }
                            ) {
                                Text(
                                    text = "Get Gemini API key",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }

                        smartKeyStatus?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = if (smartKeyBusy) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .pressBounce {
                                    triggerSmartVoiceConnect(smartKeyInput, manualTap = true)
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (smartKeyBusy) "Connecting to Google AI Studio…" else "Connect Gemini API",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (smartKeyBusy) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onPrimary
                                )
                            }
                        }

                        val savedGemini = AgentPrefs.getEffectiveGeminiApiKey(context)
                        if (savedGemini.isNotBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier
                                        .weight(1f)
                                        .pressBounce {
                                            triggerSmartVoiceConnect(savedGemini, manualTap = true)
                                        }
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 10.dp)) {
                                        Text("Change Gemini Voice", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                                    modifier = Modifier
                                        .weight(1f)
                                        .pressBounce {
                                            val testText = if (voiceLanguage == VoiceLanguagePref.HI_IN) {
                                                "नमस्ते! आपकी चुनी हुई आवाज़ तैयार है।"
                                            } else {
                                                "Hey! Your selected voice is active and ready."
                                            }
                                            onTestCartesiaVoice(testText)
                                        }
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 10.dp)) {
                                        Text("Test Voice", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }

                        TextButton(
                            onClick = { expandAdvancedBrain = !expandAdvancedBrain },
                            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)
                        ) {
                            Text(
                                text = if (expandAdvancedBrain) "Hide voice options" else "Name and AI provider",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        AnimatedVisibility(visible = expandAdvancedBrain) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = userNameInput,
                                    onValueChange = {
                                        userNameInput = it
                                        AgentPrefs.setUserName(context, it)
                                    },
                                    label = { Text("Your Name (for friendly greeting)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    BrainProviderType.entries.forEach { prov ->
                                        val active = selectedBrainProvider == prov
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                            modifier = Modifier
                                                .weight(1f)
                                                .pressBounce {
                                                    selectedBrainProvider = prov
                                                    AgentPrefs.setBrainProvider(context, prov)
                                                }
                                        ) {
                                            Text(
                                                text = when (prov) {
                                                    BrainProviderType.GEMINI_FREE -> "Gemini"
                                                    BrainProviderType.OPENROUTER_FREE -> "OpenRouter"
                                                    BrainProviderType.GROQ_FREE -> "Groq"
                                                    BrainProviderType.LOCAL_OPENAI -> "Local"
                                                },
                                                style = MaterialTheme.typography.labelMedium,
                                                textAlign = TextAlign.Center,
                                                color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp)
                                            )
                                        }
                                    }
                                }
                                if (selectedBrainProvider == BrainProviderType.LOCAL_OPENAI) {
                                    OutlinedTextField(
                                        value = localLlmUrlInput,
                                        onValueChange = {
                                            localLlmUrlInput = it
                                            AgentPrefs.setLocalLlmUrl(context, it)
                                        },
                                        label = { Text("Local Server URL (Ollama / AntiGem)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = SoftCoral.copy(alpha = 0.14f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .pressBounce {
                                            SmartVoiceKeyHub.clearVoiceKeys(context)
                                            smartKeyInput = ""
                                            lastAutoDetectedKey = ""
                                            activeVoiceBadge = AgentPrefs.frontendVoiceSummary(context)
                                            smartKeyStatus = "Switched back to Offline HD Voice."
                                        }
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 9.dp)) {
                                        Text("Use Offline Voice Only", style = MaterialTheme.typography.labelMedium, color = SoftCoral)
                                    }
                                }
                            }
                        }
                    }
                }
                    } // end AI card
                    // Card 3: About you and your preferences
                if (page == PrefPage.PROFILE) {
                // Owner Profile & Custom Instructions (always visible — used by Qwen, Gemini & quick replies!)
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("About you and your preferences", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Tell JARVIS AI your name, what you do, and how to reply — saved automatically.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedTextField(
                            value = userNameInput,
                            onValueChange = {
                                userNameInput = it
                                AgentPrefs.setUserName(context, it)
                            },
                            label = { Text("Your name") },
                            placeholder = { Text("e.g. Balaram Reddy") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = ownerRoleInput,
                            onValueChange = {
                                ownerRoleInput = it
                                AgentPrefs.setOwnerRole(context, it)
                            },
                            label = { Text("What you do") },
                            placeholder = { Text("e.g. Content creator, developer, student") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = customInstructionsInput,
                            onValueChange = {
                                customInstructionsInput = it
                                AgentPrefs.setCustomInstructions(context, it)
                            },
                            label = { Text("Custom instructions") },
                            placeholder = { Text("e.g. Reply in Hinglish, keep answers short, be friendly") },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                    } // end PROFILE card
                    // Card 4: Memory
                if (page == PrefPage.MEMORY) {
                // Full On-Device Agent Memory (AntiGem-style named Markdown memories, Always/Smart modes, Undo, History search)
                LaunchedEffect(Unit) { withContext(Dispatchers.IO) { ai.skydive.agent.core.MemoryStore.listAll(context.applicationContext) } }
                val memItems by ai.skydive.agent.core.MemoryStore.items.collectAsState()
                val memEnabled by ai.skydive.agent.core.MemoryStore.enabled.collectAsState()
                val memSaveHistory by ai.skydive.agent.core.MemoryStore.saveHistory.collectAsState()
                val memUndoable by ai.skydive.agent.core.MemoryStore.lastUndoable.collectAsState()
                var memSearch by remember { mutableStateOf("") }
                var memShowForm by remember { mutableStateOf(false) }
                var memNameInput by remember { mutableStateOf("") }
                var memTextInput by remember { mutableStateOf("") }
                var memModeInput by remember { mutableStateOf(ai.skydive.agent.core.MemoryMode.ALWAYS) }
                var memNotice by remember { mutableStateOf<String?>(null) }
                val historyDays = remember(memItems.size, memSaveHistory) {
                    ai.skydive.agent.core.MemoryStore.historyCount(context)
                }
                val filteredMem = remember(memItems, memSearch) {
                    if (memSearch.isBlank()) memItems
                    else ai.skydive.agent.core.MemoryStore.searchRanked(context, memSearch, limit = 20)
                }

                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text("What JARVIS AI remembers", style = MaterialTheme.typography.titleMedium)
                                val pinnedCount = memItems.count { it.mode == ai.skydive.agent.core.MemoryMode.ALWAYS }
                                val smartCount = memItems.size - pinnedCount
                                Text(
                                    text = "$pinnedCount always · $smartCount smart · local Markdown (zero secrets)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = { memShowForm = !memShowForm }) {
                                Text(if (memShowForm) "Close" else "+ Add", style = MaterialTheme.typography.labelMedium)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (memEnabled) SoftGreen.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, if (memEnabled) SoftGreen.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                                modifier = Modifier.pressBounce { ai.skydive.agent.core.MemoryStore.setEnabled(context, !memEnabled) }
                            ) {
                                Text(
                                    text = if (memEnabled) "Memory: On" else "Memory: Off",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (memEnabled) SoftGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (memSaveHistory) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, if (memSaveHistory) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                                modifier = Modifier.pressBounce { ai.skydive.agent.core.MemoryStore.setSaveHistory(context, !memSaveHistory) }
                            ) {
                                Text(
                                    text = if (memSaveHistory) "History: On (${historyDays}d)" else "History: Off",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (memSaveHistory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                            if (historyDays > 0) {
                                TextButton(onClick = {
                                    ai.skydive.agent.core.MemoryStore.clearHistory(context)
                                    memNotice = "Cleared past chat history."
                                }) {
                                    Text("Clear", style = MaterialTheme.typography.labelSmall, color = SoftCoral)
                                }
                            }
                        }

                        memUndoable?.let { last ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Last change (${last.action}): ${last.description.take(36)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.weight(1f).padding(end = 6.dp),
                                        maxLines = 1
                                    )
                                    TextButton(onClick = {
                                        val res = ai.skydive.agent.core.MemoryStore.undo(context, last.key)
                                        memNotice = if (res != null) "Undid memory change." else "Nothing to undo."
                                    }) {
                                        Text("Undo", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }

                        if (memShowForm) {
                            OutlinedTextField(
                                value = memNameInput,
                                onValueChange = { memNameInput = it },
                                label = { Text("Memory title") },
                                placeholder = { Text("e.g. Favorite Shows or Tone") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = memTextInput,
                                onValueChange = { memTextInput = it },
                                label = { Text("What should JARVIS AI remember?") },
                                placeholder = { Text("e.g. I love Mahabharat and concise Hinglish replies.") },
                                minLines = 2,
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                for (m in ai.skydive.agent.core.MemoryMode.entries) {
                                    val selected = memModeInput == m
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surface,
                                        border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                                        modifier = Modifier.pressBounce { memModeInput = m }
                                    ) {
                                        Text(
                                            text = if (m == ai.skydive.agent.core.MemoryMode.ALWAYS) "Always apply" else "Smart match",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.weight(1f))
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.pressBounce {
                                        val saved = ai.skydive.agent.core.MemoryStore.saveMemory(
                                            context = context,
                                            name = memNameInput.ifBlank { memTextInput.take(28) },
                                            text = memTextInput,
                                            mode = memModeInput,
                                            source = "user"
                                        )
                                        if (saved != null) {
                                            memNameInput = ""
                                            memTextInput = ""
                                            memShowForm = false
                                            memNotice = "Saved ${saved.file} (${saved.mode.label})."
                                        } else {
                                            memNotice = "Enter text without passwords, OTPs, or API keys."
                                        }
                                    }
                                ) {
                                    Text(
                                        text = "Save",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                    )
                                }
                            }
                        }

                        if (memItems.size >= 3 || memSearch.isNotBlank()) {
                            OutlinedTextField(
                                value = memSearch,
                                onValueChange = { memSearch = it },
                                label = { Text("Search memory") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        if (filteredMem.isEmpty()) {
                            Text(
                                text = if (memItems.isEmpty()) "No memories saved yet. Say 'always remember ...' or tap + Add." else "No memories match '$memSearch'.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (item in filteredMem.take(12)) {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.24f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.Top,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text(
                                                    text = item.description.ifBlank { item.file.removeSuffix(".md") },
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1
                                                )
                                                Text(
                                                    text = item.text,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 2
                                                )
                                            }
                                            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Surface(
                                                    shape = RoundedCornerShape(999.dp),
                                                    color = if (item.mode == ai.skydive.agent.core.MemoryMode.ALWAYS) {
                                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                                    } else {
                                                        MaterialTheme.colorScheme.surfaceVariant
                                                    },
                                                    modifier = Modifier.pressBounce {
                                                        ai.skydive.agent.core.MemoryStore.toggleMode(context, item.id)
                                                    }
                                                ) {
                                                    Text(
                                                        text = item.mode.label,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = if (item.mode == ai.skydive.agent.core.MemoryMode.ALWAYS) {
                                                            MaterialTheme.colorScheme.primary
                                                        } else {
                                                            MaterialTheme.colorScheme.onSurfaceVariant
                                                        },
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                    )
                                                }
                                                Text(
                                                    text = "Delete",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = SoftCoral,
                                                    modifier = Modifier.pressBounce {
                                                        ai.skydive.agent.core.MemoryStore.deleteByIdOrQuery(context, item.id, recordUndoKey = "ui_${System.nanoTime()}")
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        memNotice?.let { msg ->
                            Text(msg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                    } // end MEMORY card
                    // Card 5: History & recent tasks
                if (page == PrefPage.TASKS) {
                // SoloDive-inspired Control Gate, Readiness Badge & Session-Only Task Timeline
                val gateTimeline by ai.skydive.agent.control.ExecutionControlGate.timeline.collectAsState()
                val gateTimeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                val readiness = ai.skydive.agent.control.ControlReadiness.evaluate(
                    userPaused = gateTimeline.userPaused,
                    unresolvedCount = gateTimeline.unresolvedCount,
                    accessibilityConnected = ai.skydive.agent.accessibility.SkydiveAccessibilityService.instance != null,
                    hasOnDeviceModel = LocalModelManager.activeReadyModel(context) != null,
                    hasCloudKey = AgentPrefs.hasLiveHybridBrainConfigured(context),
                    antiGemLive = McpState.isAgentActivelyListening()
                )
                val readinessTint = when (readiness) {
                    ai.skydive.agent.control.ControlReadiness.READY -> SoftGreen
                    ai.skydive.agent.control.ControlReadiness.PAUSED_BY_USER,
                    ai.skydive.agent.control.ControlReadiness.UNRESOLVED -> SoftCoral
                    else -> WarmAmber
                }
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, readinessTint.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text("Tasks and recent actions", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = gateTimeline.blockMessage()
                                        ?: "Single-flight execution lock · no prompts or secrets saved.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = readinessTint.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, readinessTint.copy(alpha = 0.4f))
                            ) {
                                Text(
                                    text = readiness.badgeText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = readinessTint,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val isPausedOrUnresolved = gateTimeline.userPaused || gateTimeline.unresolvedCount > 0
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (isPausedOrUnresolved) SoftGreen.copy(alpha = 0.16f) else WarmAmber.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, (if (isPausedOrUnresolved) SoftGreen else WarmAmber).copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .weight(1f)
                                    .pressBounce {
                                        if (isPausedOrUnresolved) {
                                            ai.skydive.agent.control.ExecutionControlGate.resumeAfterUserConfirmation(
                                                userConfirmed = true,
                                                acknowledgeUnresolved = true
                                            )
                                            McpState.setMode(AgentMode.ACT)
                                            AgentPrefs.setMode(context, AgentMode.ACT)
                                            McpState.setCaption("Ready to help")
                                        } else {
                                            ai.skydive.agent.accessibility.SkydiveAccessibilityService.bumpEpoch("settings_takeover", isUserTakeover = true)
                                            ai.skydive.agent.control.ExecutionControlGate.pauseByUserTakeover("settings_takeover")
                                            McpState.setHighlight(null)
                                            McpState.setMode(AgentMode.PAUSE)
                                            AgentPrefs.setMode(context, AgentMode.PAUSE)
                                            McpState.setCaption("Paused — your turn")
                                        }
                                    }
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 10.dp)) {
                                    Text(
                                        text = if (isPausedOrUnresolved) "Resume Control" else "Take Over (Pause)",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isPausedOrUnresolved) SoftGreen else WarmAmber
                                    )
                                }
                            }
                            if (gateTimeline.records.isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                                    modifier = Modifier.pressBounce {
                                        ai.skydive.agent.control.ExecutionControlGate.clearTimeline()
                                    }
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                        Text(
                                            text = "Clear",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        if (gateTimeline.records.isEmpty()) {
                            Text(
                                text = "No actions recorded in this session yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (rec in gateTimeline.records.asReversed().take(5)) {
                                    val latest = rec.latestKind
                                    val tone = when (latest) {
                                        ai.skydive.agent.control.RunReceiptKind.COMPLETED -> SoftGreen
                                        ai.skydive.agent.control.RunReceiptKind.BLOCKED_BEFORE_DISPATCH,
                                        ai.skydive.agent.control.RunReceiptKind.BLOCKED_AFTER_ATTEMPT,
                                        ai.skydive.agent.control.RunReceiptKind.OUTCOME_UNCONFIRMED -> SoftCoral
                                        else -> MaterialTheme.colorScheme.primary
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                            Text(
                                                text = "#${rec.number} · ${rec.route.label}",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                text = "${rec.owner.displayName} · ${latest?.title ?: "Running"}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = tone
                                            )
                                        }
                                        Text(
                                            text = gateTimeFmt.format(Date(rec.startedAtMs)),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp)
                        .pressBounce { expandHistory = !expandHistory },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Recent Activity", style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (activity.isNotEmpty() && expandHistory) {
                            TextButton(onClick = onClearActivity) {
                                Text("Clear", color = SoftCoral)
                            }
                        }
                        Icon(
                            imageVector = if (expandHistory) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null
                        )
                    }
                }

                AnimatedVisibility(visible = expandHistory) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (activity.isEmpty()) {
                            Text(
                                text = "Nothing logged yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                            activity.asReversed().take(20).forEach { entry ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = entry.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = timeFmt.format(Date(entry.timestampMs)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                    } // end TASKS card
                    // Card 6: Custom voice server (optional)
                if (page == PrefPage.LOCAL) {
                // Local Zero-API Neural Voice (Chatterbox / Kokoro / Piper HTTP server)
                var localTtsUrl by remember { mutableStateOf(AgentPrefs.getLocalTtsUrl(context)) }
                var localTtsVoice by remember { mutableStateOf(AgentPrefs.getLocalTtsVoice(context)) }
                var localTtsLive by remember { mutableStateOf<Boolean?>(null) }
                var localTtsHint by remember { mutableStateOf<String?>(null) }
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    border = BorderStroke(
                        1.dp,
                        if (localTtsLive == true) SoftGreen.copy(alpha = 0.45f)
                        else MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text("Speech server", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "Connect Chatterbox-Nano / Multilingual-hi or Kokoro on your Mac/PC — free humanized speech, no API key. Falls back to Free Google HD Voice automatically.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (localTtsLive != null) {
                                Text(
                                    text = if (localTtsLive == true) "Connected" else "Offline",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (localTtsLive == true) SoftGreen else WarmAmber
                                )
                            }
                        }
                        OutlinedTextField(
                            value = localTtsUrl,
                            onValueChange = {
                                localTtsUrl = it
                                AgentPrefs.setLocalTtsUrl(context, it)
                            },
                            label = { Text("Server URL (optional)") },
                            placeholder = { Text(ai.skydive.agent.voice.LocalNeuralTtsClient.DEFAULT_URL) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(ai.skydive.agent.voice.LocalNeuralTtsClient.CHATTERBOX_PRESETS) { preset ->
                                val selected = localTtsVoice == preset.id
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent,
                                    border = BorderStroke(
                                        1.dp,
                                        if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                                        else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                                    ),
                                    modifier = Modifier.pressBounce {
                                        localTtsVoice = preset.id
                                        AgentPrefs.setLocalTtsVoice(context, preset.id)
                                    }
                                ) {
                                    Text(
                                        text = preset.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                modifier = Modifier
                                    .weight(1f)
                                    .pressBounce {
                                        val urlToTest = localTtsUrl.ifBlank {
                                            ai.skydive.agent.voice.LocalNeuralTtsClient.DEFAULT_URL
                                        }
                                        localTtsUrl = urlToTest
                                        AgentPrefs.setLocalTtsUrl(context, urlToTest)
                                        AgentPrefs.setActiveVoiceProvider(context, "local_tts")
                                        localTtsHint = "Checking $urlToTest…"
                                        uiScope.launch(Dispatchers.IO) {
                                            val ok = ai.skydive.agent.voice.LocalNeuralTtsClient.isReachable(urlToTest)
                                            withContext(Dispatchers.Main) {
                                                localTtsLive = ok
                                                activeVoiceBadge = AgentPrefs.frontendVoiceSummary(context)
                                                localTtsHint = if (ok) {
                                                    "Connected! Using $localTtsVoice with zero API key."
                                                } else {
                                                    "Server not reachable — run server/chatterbox_tts_server.py on Mac/PC, or JARVIS AI uses Free Google HD Voice."
                                                }
                                            }
                                        }
                                    }
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 9.dp)) {
                                    Text("Connect & Test", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                                modifier = Modifier.pressBounce {
                                    localTtsUrl = ""
                                    localTtsLive = null
                                    AgentPrefs.setLocalTtsUrl(context, "")
                                    AgentPrefs.setActiveVoiceProvider(context, "auto")
                                    activeVoiceBadge = AgentPrefs.frontendVoiceSummary(context)
                                    localTtsHint = "Switched to Free Natural HD Voice."
                                }
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                                    Text("Use HD", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        localTtsHint?.let { msg ->
                            Text(msg, style = MaterialTheme.typography.labelSmall, color = if (localTtsLive == true) SoftGreen else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                    } // end LOCAL card
                    // Card 7: Voice & language
                if (page == PrefPage.VOICE) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                    Column(Modifier.padding(16.dp)) {
                Text("Spoken language", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VoiceLanguagePref.entries.forEach { pref ->
                        val selected = voiceLanguage == pref
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f) else Color.Transparent
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .pressBounce { onSelectVoiceLanguage(pref) }
                        ) {
                            Text(
                                text = pref.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                Spacer(modifier = Modifier.height(14.dp))

                Text("Choose a character", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))
                CharacterSelectorRow(
                    selectedId = characterId,
                    onSelect = onSelectCharacter
                )

                Spacer(modifier = Modifier.height(14.dp))
                Text("Conversation style", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Choose how formal or friendly JARVIS AI sounds.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                var selectedBond by remember { mutableStateOf(AgentPrefs.getRelationshipBond(context)) }
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(ai.skydive.agent.core.RelationshipBond.entries) { bond ->
                        val isSelected = selectedBond == bond
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                            border = BorderStroke(
                                if (isSelected) 1.6.dp else 1.dp,
                                if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
                            ),
                            modifier = Modifier.pressBounce {
                                selectedBond = bond
                                AgentPrefs.setRelationshipBond(context, bond)
                                McpState.notifyPrefsUpdated()
                            }
                        ) {
                            Text(
                                text = bond.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                            )
                        }
                    }
                }

                    }
                    }
                } // end VOICE card
                    // Card 8: On-device AI (Offline Qwen / Gemma)
                if (page == PrefPage.OFFLINE) {
                    val liteRtState by OnDeviceLiteRtBrain.state.collectAsState()
                // Local AI Models (Qwen & Gemma) — Download right inside JARVIS AI OR Connect local server
                var qwenStatus by remember { mutableStateOf(QwenLocalHub.cachedStatus()) }
                var qwenChecking by remember { mutableStateOf(false) }
                var modelFeedback by remember { mutableStateOf<String?>(null) }
                var modelVersion by remember { mutableStateOf(0) }
                var pendingDownloadModelId by remember { mutableStateOf<String?>(null) }
                var showExternalLocal by remember { mutableStateOf(false) }
                val dlState by LocalModelManager.downloadState.collectAsState()
                var backendPref by remember(modelVersion) {
                    mutableStateOf(AgentPrefs.getOnDeviceBackend(context))
                }
                val runtimeReady = remember(modelVersion, dlState.activeModelId, dlState.statusText) {
                    LocalModelManager.isRuntimeInstalled(context)
                }
                val selectedModelId = remember(modelVersion, dlState.activeModelId, dlState.statusText) {
                    AgentPrefs.getOnDeviceModelId(context)
                }
                val isInstallingRuntime = dlState.activeModelId == LocalModelManager.RUNTIME_ID
                val supportedAbi = remember { LocalModelManager.supportedAbi() }
                LaunchedEffect(showSettingsSheet) {
                    if (showSettingsSheet) {
                        qwenChecking = true
                        qwenStatus = withContext(Dispatchers.IO) { QwenLocalHub.probeLocalQwen(force = true) }
                        qwenChecking = false
                    }
                }
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    border = BorderStroke(
                        1.dp,
                        if ((runtimeReady && LocalModelManager.activeReadyModel(context) != null) || qwenStatus.online) {
                            SoftGreen.copy(alpha = 0.45f)
                        } else {
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                        }
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("Offline AI on this phone", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = when {
                                    liteRtState.loading != null -> "Loading ${liteRtState.loading} on phone…"
                                    liteRtState.loadedModel != null -> {
                                        val speedTag = if (liteRtState.lastTtftMs > 0) {
                                            " · First text ${liteRtState.lastTtftMs} ms · Total ${liteRtState.lastTotalMs} ms"
                                        } else ""
                                        "Running ${liteRtState.loadedModel} on ${(liteRtState.activeBackend ?: backendPref).uppercase()} · Load ${liteRtState.loadMs} ms$speedTag"
                                    }
                                    runtimeReady && LocalModelManager.activeReadyModel(context) != null -> "Ready · ${LocalModelManager.activeReadyModel(context)?.displayName} runs directly inside JARVIS AI (GPU with CPU fallback)."
                                    else -> "Runs Qwen 3, Qwen 2.5 & Gemma 4 right on your phone (AntiGem's LiteRT-LM ${LocalModelManager.RUNTIME_VERSION} engine) — zero Termux, zero API key."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (liteRtState.loadedModel != null || (runtimeReady && LocalModelManager.activeReadyModel(context) != null)) {
                                    SoftGreen
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            liteRtState.error?.let { err ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Text(
                                        text = "Engine error: $err",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SoftCoral,
                                        modifier = Modifier.weight(1f).padding(end = 6.dp)
                                    )
                                    Text(
                                        text = "Copy",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.pressBounce {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText("JARVIS AI LiteRT-LM Error", err))
                                            modelFeedback = "Copied error details!"
                                        }
                                    )
                                }
                            }
                        }

                        // Step 1: One-time LiteRT-LM runtime (~20 MB) + GPU/CPU switch
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                1.dp,
                                if (runtimeReady) SoftGreen.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(11.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(
                                            text = "Step 1 · Install offline support (~20 MB)",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = when {
                                                runtimeReady -> "Installed · ${supportedAbi ?: "arm64-v8a"} native library"
                                                supportedAbi == null -> "Needs an arm64-v8a or x86_64 Android phone."
                                                else -> "One-time Google Maven download — keeps the APK small."
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (runtimeReady) SoftGreen else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (isInstallingRuntime) {
                                        TextButton(onClick = { LocalModelManager.cancelDownload() }) {
                                            Text("Cancel", color = SoftCoral, style = MaterialTheme.typography.labelSmall)
                                        }
                                    } else if (runtimeReady) {
                                        TextButton(
                                            onClick = {
                                                LocalModelManager.deleteRuntime(context)
                                                modelVersion++
                                                modelFeedback = "Removed LiteRT-LM engine."
                                            }
                                        ) {
                                            Text("Remove", color = SoftCoral, style = MaterialTheme.typography.labelSmall)
                                        }
                                    } else {
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = if (supportedAbi != null && dlState.activeModelId == null) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.surfaceVariant
                                            },
                                            modifier = Modifier.pressBounce {
                                                if (supportedAbi != null && dlState.activeModelId == null) {
                                                    modelFeedback = null
                                                    uiScope.launch(Dispatchers.IO) {
                                                        val ok = LocalModelManager.installRuntime(context)
                                                        withContext(Dispatchers.Main) {
                                                            modelVersion++
                                                            if (ok) {
                                                                modelFeedback = "LiteRT-LM engine installed!"
                                                                LocalModelManager.activeReadyModel(context)?.let { active ->
                                                                    OnDeviceLiteRtBrain.warmUp(context, active, backendPref)
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        ) {
                                            Text(
                                                text = "Install",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (supportedAbi != null && dlState.activeModelId == null) {
                                                    MaterialTheme.colorScheme.onPrimary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                            )
                                        }
                                    }
                                }

                                if (isInstallingRuntime) {
                                    LinearProgressIndicator(
                                        progress = { dlState.progress },
                                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(999.dp))
                                    )
                                    Text(
                                        text = dlState.statusText ?: "Installing LiteRT-LM engine…",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Hardware:",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    listOf("gpu" to "GPU (Fast)", "cpu" to "CPU (Safe)").forEach { (id, label) ->
                                        val active = backendPref == id
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                            border = BorderStroke(
                                                1.dp,
                                                if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f) else Color.Transparent
                                            ),
                                            modifier = Modifier.pressBounce {
                                                if (backendPref != id) {
                                                    AgentPrefs.setOnDeviceBackend(context, id)
                                                    backendPref = id
                                                    OnDeviceLiteRtBrain.unload()
                                                    modelVersion++
                                                    modelFeedback = "Switched to ${id.uppercase()} (auto-fallback enabled)."
                                                    LocalModelManager.activeReadyModel(context)?.let { activeSpec ->
                                                        OnDeviceLiteRtBrain.warmUp(context, activeSpec, id)
                                                    }
                                                }
                                            }
                                        ) {
                                            Text(
                                                text = label,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Step 2: Verified ungated .litertlm models
                        Text(
                            text = "Step 2 · Pick an Offline Model",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        LocalModelManager.CATALOG.forEach { spec ->
                            val isDownloaded = remember(modelVersion, dlState.activeModelId, dlState.statusText) {
                                LocalModelManager.isDownloaded(context, spec)
                            }
                            val isActiveBrain = isDownloaded && (
                                selectedModelId == spec.id ||
                                    (selectedModelId.isEmpty() && LocalModelManager.activeReadyModel(context)?.id == spec.id)
                                )
                            val isDownloadingThis = dlState.activeModelId == spec.id
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(
                                    1.dp,
                                    when {
                                        isActiveBrain -> SoftGreen.copy(alpha = 0.65f)
                                        isDownloaded -> SoftGreen.copy(alpha = 0.35f)
                                        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
                                    }
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(11.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                            Text(
                                                text = "${spec.displayName}  ·  ${spec.sizeLabel}  ·  ${spec.minRamGb} GB+",
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                text = spec.description,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (isDownloadingThis) {
                                            TextButton(onClick = { LocalModelManager.cancelDownload() }) {
                                                Text("Cancel", color = SoftCoral, style = MaterialTheme.typography.labelSmall)
                                            }
                                        } else if (isActiveBrain) {
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = SoftGreen.copy(alpha = 0.16f)
                                            ) {
                                                Text(
                                                    text = "Active",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = SoftGreen,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                                )
                                            }
                                        } else if (isDownloaded) {
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.pressBounce {
                                                    AgentPrefs.setOnDeviceModelId(context, spec.id)
                                                    AgentPrefs.setOnDeviceBrainEnabled(context, true)
                                                    LocalModelManager.invalidateStatusCache(context)
                                                    modelVersion++
                                                    if (runtimeReady) {
                                                        OnDeviceLiteRtBrain.warmUp(context, spec, backendPref)
                                                        modelFeedback = "${spec.displayName} is now your active on-device brain!"
                                                    } else {
                                                        modelFeedback = "${spec.displayName} selected — tap Install in Step 1 to run it."
                                                    }
                                                }
                                            ) {
                                                Text(
                                                    text = "Use this model",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onPrimary,
                                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
                                                )
                                            }
                                        } else {
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = if (dlState.activeModelId == null) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.surfaceVariant
                                                },
                                                modifier = Modifier.pressBounce {
                                                    if (dlState.activeModelId == null) {
                                                        modelFeedback = null
                                                        pendingDownloadModelId = spec.id
                                                        uiScope.launch(Dispatchers.IO) {
                                                            val ok = LocalModelManager.installRuntimeAndDownloadModel(context, spec)
                                                            withContext(Dispatchers.Main) {
                                                                pendingDownloadModelId = null
                                                                modelVersion++
                                                                if (ok) {
                                                                    OnDeviceLiteRtBrain.warmUp(context, spec, backendPref)
                                                                    modelFeedback = "${spec.displayName} ready & active on ${backendPref.uppercase()}!"
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            ) {
                                                Text(
                                                    text = "Download",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (dlState.activeModelId == null) {
                                                        MaterialTheme.colorScheme.onPrimary
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                                )
                                            }
                                        }
                                    }

                                    if (isDownloadingThis || (isInstallingRuntime && pendingDownloadModelId == spec.id)) {
                                        LinearProgressIndicator(
                                            progress = { dlState.progress },
                                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(999.dp))
                                        )
                                        Text(
                                            text = dlState.statusText ?: if (isInstallingRuntime) "Installing engine first…" else "Downloading…",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    } else if (isDownloaded) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            TextButton(
                                                onClick = {
                                                    LocalModelManager.deleteModel(context, spec)
                                                    modelVersion++
                                                    modelFeedback = "Deleted ${spec.displayName} to free space."
                                                }
                                            ) {
                                                Text("Delete", color = SoftCoral, style = MaterialTheme.typography.labelSmall)
                                            }
                                            if (isActiveBrain && !runtimeReady) {
                                                Text(
                                                    text = "Install offline support first",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = WarmAmber,
                                                    modifier = Modifier.align(Alignment.CenterVertically)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Optional collapsible fallback for external Ollama / llama.cpp on 127.0.0.1
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .pressBounce { showExternalLocal = !showExternalLocal },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Use an AI model on your computer (optional)",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = if (showExternalLocal) "Hide" else "Show",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (showExternalLocal) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = when {
                                        qwenChecking -> "Checking 127.0.0.1…"
                                        qwenStatus.online -> "Connected · ${qwenStatus.serverKind} · ${qwenStatus.modelName}"
                                        else -> "No local HTTP server detected on 127.0.0.1."
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (qwenStatus.online) SoftGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = {
                                        uiScope.launch {
                                            qwenChecking = true
                                            qwenStatus = withContext(Dispatchers.IO) { QwenLocalHub.probeLocalQwen(force = true) }
                                            qwenChecking = false
                                        }
                                    }
                                ) {
                                    Text("Connect", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                LocalModelManager.CATALOG.take(2).forEach { spec ->
                                    Text(
                                        text = "Copy Ollama: ${spec.ollamaTag}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.pressBounce {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText("Ollama ${spec.displayName}", LocalModelManager.runCommandOllama(spec)))
                                            modelFeedback = "Copied Termux Ollama command for ${spec.ollamaTag}!"
                                        }
                                    )
                                }
                            }
                        }

                        dlState.error?.let { err ->
                            Text(text = err, style = MaterialTheme.typography.labelSmall, color = SoftCoral)
                        }
                        modelFeedback?.let { msg ->
                            Text(text = msg, style = MaterialTheme.typography.labelSmall, color = SoftGreen)
                        }
                    }
                }

                    } // end OFFLINE card
                    // Card 9: Appearance (theme, colors, font)
                if (page == PrefPage.LOOK) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                    Column(Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .pressBounce { onToggleTheme() },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = if (themePreference == "dark") Icons.Rounded.DarkMode else Icons.Rounded.LightMode,
                            contentDescription = "Theme",
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text("Appearance", style = MaterialTheme.typography.titleMedium)
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = if (themePreference == "dark") "Dark" else "Light",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Colors",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SkydivePalettes.forEach { pal ->
                        val selected = colorPaletteId == pal.id
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(
                                1.2.dp,
                                if (selected) Color(pal.swatchHex) else Color.Transparent
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .pressBounce { onSelectColorPalette(pal.id) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 9.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(Color(pal.swatchHex))
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = pal.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Font",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SkydiveFontPresets.forEach { fp ->
                        val selected = fontPresetId == fp.id
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(
                                1.2.dp,
                                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.65f) else Color.Transparent
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .pressBounce { onSelectFontPreset(fp.id) }
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "Aa",
                                    fontFamily = fp.displayFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1
                                )
                                Text(
                                    text = fp.label,
                                    fontFamily = fp.labelFamily,
                                    fontSize = 10.sp,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                    }
                    }
                } // end LOOK card
                    // Card 10: Phone controls
                if (page == PrefPage.PHONE) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                    Column(Modifier.padding(16.dp)) {
                var autoHoloHud by remember { mutableStateOf(AgentPrefs.isAutoHoloHudEnabled(context)) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp)
                        .pressBounce {
                            autoHoloHud = !autoHoloHud
                            AgentPrefs.setAutoHoloHudEnabled(context, autoHoloHud)
                        },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Floating visual explanations", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = if (autoHoloHud) {
                                "Show visual answers over the app you’re using."
                            } else {
                                "Manual — tap 'Glass HUD' on any card to open"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (autoHoloHud) SoftGreen.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = if (autoHoloHud) "On" else "Off",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (autoHoloHud) SoftGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp)
                        .pressBounce { onToggleAutoSkipAds(!autoSkipAds) },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Auto-Skip Ads & Popups", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = if (autoSkipAds) {
                                "Active in media apps · Skipped $adsSkippedCount ad${if (adsSkippedCount == 1) "" else "s"} this session"
                            } else {
                                "Paused — say \"skip ad\" anytime to skip manually"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (autoSkipAds) SoftGreen.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = if (autoSkipAds) "On" else "Off",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (autoSkipAds) SoftGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp)
                        .pressBounce {
                            showSettingsSheet = false
                            showQuickToolsSheet = true
                        },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Phone controls", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Choose how JARVIS AI controls apps, reads the screen and uses phone tools.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text("Open", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp)
                        .pressBounce {
                            showSettingsSheet = false
                            showAutomationStudioSheet = true
                        },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Automation Studio", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = if (ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL) {
                                "Choose whether JARVIS AI can call, reply to messages or scroll videos."
                            } else {
                                "Set up calls, message drafts and shortcuts."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text("Open", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp)
                        .pressBounce {
                            showSettingsSheet = false
                            showMacrosSheet = true
                        },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Routines & Macros", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "${macros.size} saved routines (Cinema, Focus & custom)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text("Open", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }

                if (ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp)
                        .pressBounce {
                            OverlayService.start(context)
                        },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Show Floating Robot", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Reopen the floating 3D JARVIS AI icon after tapping Quit",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text("Show", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                }

                    }
                    }
                } // end PHONE card
                    // Card 11: Permissions (Simple 4-Permission Setup)
                if (page == PrefPage.ACCESS) {
                        var checkingUpdate by remember { mutableStateOf(false) }
                        var updateStatusMsg by remember { mutableStateOf<String?>(null) }
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "Simple permissions only — calls, SMS, contacts & storage permissions have been removed.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                            if (ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL) {
                                PermissionCard(
                                    icon = Icons.Rounded.TouchApp,
                                    title = "Screen Control (Accessibility)",
                                    description = "Turn on first — watch screen, tap buttons & control apps",
                                    granted = permissions.screenControl,
                                    onClick = onRequestPermissionScreen
                                )
                                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU && !permissions.screenControl) {
                                    PermissionCard(
                                        icon = Icons.Rounded.LockOpen,
                                        title = "Unlock Restricted Setting (Android 13–16)",
                                        description = "Switch greyed out or ⋮ hidden? Tap here for the step-by-step fix",
                                        granted = false,
                                        onClick = onRequestPermissionUnlockScreen
                                    )
                                }
                                PermissionCard(
                                    icon = Icons.Rounded.Layers,
                                    title = "Floating Overlay",
                                    description = "Floating 3D JARVIS AI robot & 1-tap Stop over other apps",
                                    granted = permissions.floatingHelper,
                                    onClick = onRequestPermissionOverlay
                                )
                            }
                            PermissionCard(
                                icon = Icons.Rounded.Mic,
                                title = "Microphone",
                                description = "Voice calls and spoken commands",
                                granted = permissions.microphone,
                                onClick = onRequestPermissionMic
                            )
                            PermissionCard(
                                icon = Icons.Rounded.NotificationsActive,
                                title = "Notifications",
                                description = "Keep call controls and connection status visible",
                                granted = permissions.backgroundAlert,
                                onClick = onRequestPermissionNotifications
                            )
                            Spacer(Modifier.height(4.dp))
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Jarvis AI v${ai.skydive.agent.BuildConfig.VERSION_NAME}",
                                                style = MaterialTheme.typography.titleSmall
                                            )
                                            Text(
                                                text = availableUpdate?.let { "New version ${it.versionTag} ready to download" }
                                                    ?: updateStatusMsg
                                                    ?: "Check for the latest APK update",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (availableUpdate != null) SoftGreen else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (availableUpdate != null) {
                                            TextButton(onClick = { onDownloadUpdate(availableUpdate) }) {
                                                Text("Download", style = MaterialTheme.typography.labelLarge)
                                            }
                                        } else {
                                            TextButton(
                                                enabled = !checkingUpdate,
                                                onClick = {
                                                    checkingUpdate = true
                                                    updateStatusMsg = "Checking…"
                                                    onCheckForUpdates { found ->
                                                        checkingUpdate = false
                                                        updateStatusMsg = if (found != null) {
                                                            "Update ${found.versionTag} available!"
                                                        } else {
                                                            "You're on the latest version."
                                                        }
                                                    }
                                                }
                                            ) {
                                                Text(
                                                    if (checkingUpdate) "Checking…" else "Check Updates",
                                                    style = MaterialTheme.typography.labelMedium
                                                )
                                            }
                                        }
                                    }
                                    SystemPickerActions()
                                    var showPrivacySummary by remember { mutableStateOf(false) }
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Privacy Policy & AI Safety",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        TextButton(onClick = { showPrivacySummary = true }) {
                                            Text("View", style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                    if (showPrivacySummary) {
                                        PrivacyPolicySummaryDialog(onDismiss = { showPrivacySummary = false })
                                    }
                                }
                            }
                        }
                    } // end ACCESS card
                    // Card 12: Contacts & Creator channels
                if (page == PrefPage.CONTACT) {
                        ImportantContactsCard()
                        Spacer(Modifier.height(16.dp))
                // Permanent built-in creator channels (Subscribe / Follow)
                var channelNotice by remember { mutableStateOf<String?>(null) }

                fun openChannel(rawUrl: String, label: String) {
                    val fullUrl = rawUrl.trim()
                    val ok = runCatching {
                        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(fullUrl))
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                        true
                    }.getOrDefault(false)
                    channelNotice = if (ok) null else "Couldn't open that $label link."
                }

                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Connect with me", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        CreatorChannelRow(true, true) {
                            openChannel(AgentPrefs.DEFAULT_YOUTUBE_CHANNEL_URL, "YouTube channel")
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f))
                        CreatorChannelRow(false, true) {
                            openChannel(AgentPrefs.DEFAULT_WHATSAPP_CHANNEL_URL, "WhatsApp channel")
                        }

                        channelNotice?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                    } // end CONTACT card
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    // Auto-opened Gemini Voice Picker Sheet after pasting a Google AI Studio API key
    if (showSpeakerPicker && pickerSpeakers.isNotEmpty()) {
        SpeakerPickerBottomSheet(
            pickerKind = pickerKind,
            pickerKey = pickerKey,
            pickerSpeakers = pickerSpeakers,
            voiceLanguage = voiceLanguage,
            onDismiss = { showSpeakerPicker = false },
            onConfirmed = { _, greeting ->
                activeVoiceBadge = AgentPrefs.frontendVoiceSummary(context)
                selectedBrainProvider = AgentPrefs.getBrainProvider(context)
                brainApiKeyInput = AgentPrefs.getBrainApiKey(context)
                smartKeyInput = ""
                lastAutoDetectedKey = ""
                smartKeyStatus = "All set! Using ${activeVoiceBadge}."
                showSpeakerPicker = false
                onTestCartesiaVoice(greeting)
            }
        )
    }

    if (pendingConfirmation != null && !isInLiveCall) {
        val confirmSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onCancelSensitiveAction,
            sheetState = confirmSheetState,
            containerColor = Color.Transparent
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .navigationBarsPadding()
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
    }
    if (showCharacterPicker) {
        CharacterPickerBottomSheet(
            selectedId = characterId,
            onSelect = onSelectCharacter,
            onDismiss = { showCharacterPicker = false }
        )
    }

    if (showQuickToolsSheet) {
        QuickToolsBottomSheet(
            mode = mode,
            deviceState = deviceState,
            adsSkippedCount = adsSkippedCount,
            onSelectMode = onSelectMode,
            onWindowQuickAction = { action ->
                showQuickToolsSheet = false
                onWindowQuickAction(action)
            },
            onQuickScreenOcr = {
                showQuickToolsSheet = false
                onQuickScreenOcr()
            },
            onToggleFlashlight = onToggleFlashlight,
            onOpenAutomationStudio = {
                showQuickToolsSheet = false
                showAutomationStudioSheet = true
            },
            onDismiss = { showQuickToolsSheet = false }
        )
    }

    if (showAutomationStudioSheet) {
        AutomationStudioSheet(
            onOpenPermissions = {
                showAutomationStudioSheet = false
                onOpenPermissions()
            },
            onDismiss = { showAutomationStudioSheet = false }
        )
    }

    if (showMacrosSheet) {
        val macroSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showMacrosSheet = false },
            sheetState = macroSheetState,
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(520.dp)
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .navigationBarsPadding()
            ) {
                MacroStudioPanel(
                    macros = macros,
                    onRunMacro = {
                        showMacrosSheet = false
                        onRunMacro(it)
                    },
                    onSaveMacro = onSaveMacro,
                    onDeleteMacro = onDeleteMacro
                )
            }
        }
    }

    // Full-screen ChatGPT Voice / Gemini Live style phone-call screen
    val callStartedAtMs by McpState.callStartedAtMs.collectAsState()
    val callMuted by McpState.callMuted.collectAsState()
    val liveModeLabel by McpState.liveModeLabel.collectAsState()
    AnimatedVisibility(
        visible = isInLiveCall,
        enter = fadeIn(tween(240)),
        exit = fadeOut(tween(200))
    ) {
        val voiceLabel = remember(activeVoiceBadge, liveModeLabel) {
            liveModeLabel.ifBlank {
                activeVoiceBadge
                    .replace("Free Natural HD Voice", "Local HD Voice")
            }
        }
        LiveVoiceCallOverlay(
            orbState = orbState,

            caption = caption,
            activeVoiceLabel = voiceLabel,
            callStartedAtMs = callStartedAtMs,
            isMuted = callMuted,
            characterId = characterId,
            pendingConfirmation = pendingConfirmation,
            onConfirmSensitiveAction = onConfirmSensitiveAction,
            onCancelSensitiveAction = onCancelSensitiveAction,
            onInterrupt = onInterruptLiveCall,
            onToggleMute = onToggleCallMute,
            onFloatCall = onFloatCall,
            onEndCall = onEndLiveCall
        )
    }
}

@Composable
private fun SystemPickerActions() {
    val context = LocalContext.current
    fun notice(message: String) {
        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
    }
    val photoPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            HoloImageEngine.selectPhoto(uri)
            notice("Photo ready for text recognition or a hologram")
        }
    }
    val contactPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickContact()
    ) { uri ->
        if (uri != null) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                .onFailure { notice("Couldn’t open this contact") }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        TextButton(onClick = {
            runCatching {
                photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(
                    androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly
                ))
            }.onFailure { notice("No photo picker available") }
        }) { Text("Choose photo") }
        TextButton(onClick = {
            runCatching { contactPicker.launch(null) }.onFailure { notice("No contacts app available") }
        }) { Text("Open contact") }
    }

    val selected by HoloImageEngine.currentPhoto.collectAsState()
    selected?.let { photo ->
        androidx.compose.runtime.key(photo) {
            SelectedPhotoTextAction(photo)
            SelectedPhotoCutout(photo)
            TextButton(onClick = { HoloImageEngine.clearSelection() }) { Text("Clear selected photo") }
        }
    }
}

@Composable
private fun SelectedPhotoTextAction(photo: android.net.Uri) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    TextButton(
        enabled = !busy,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            if (busy) return@TextButton
            busy = true
            error = null
            scope.launch {
                try {
                    val recognized = withContext(Dispatchers.IO) {
                        ImageToolsHub.extractText(app, photo.toString()).text.trim()
                    }
                    if (recognized.isEmpty()) error = "No readable text found. Try a clearer photo."
                    else result = recognized
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: SecurityException) {
                    error = "Photo access expired. Choose the photo again."
                } catch (_: Exception) {
                    error = "Couldn’t read this photo. Try again after the text recognition model downloads."
                } finally {
                    busy = false
                }
            }
        }
    ) {
        Text(if (busy) "Reading photo on this device…" else "Read text from selected photo")
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    result?.let { text ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { result = null },
            title = { Text("Text from photo") },
            text = {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(text, Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()))
                }
            },
            confirmButton = {
                TextButton(onClick = { result = null }) { Text("Done") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickToolsBottomSheet(
    mode: AgentMode,
    deviceState: DeviceStateSnapshot?,
    adsSkippedCount: Int,
    onSelectMode: (AgentMode) -> Unit,
    onWindowQuickAction: (String) -> Unit,
    onQuickScreenOcr: () -> Unit,
    onToggleFlashlight: () -> Unit,
    onOpenAutomationStudio: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Quick Tools", style = MaterialTheme.typography.titleLarge)
                if (deviceState != null && deviceState.batteryPercent >= 0) {
                    val bat = "${deviceState.batteryPercent}%" + if (deviceState.isCharging) " ⚡" else ""
                    val net = if (deviceState.wifiConnected) "Wi-Fi" else if (deviceState.networkConnected) "Data" else "Offline"
                    Text(
                        text = "$bat · $net" + if (adsSkippedCount > 0) " · $adsSkippedCount ads skipped" else "",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text("Mode", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    AgentMode.ACT to "Act",
                    AgentMode.GUIDE to "Guide",
                    AgentMode.PAUSE to "Pause"
                ).forEach { (m, label) ->
                    val selected = mode == m
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .weight(1f)
                            .pressBounce { onSelectMode(m) }
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 11.dp)
                        )
                    }
                }
            }

            Text("Screen Actions", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                    modifier = Modifier
                        .weight(1f)
                        .pressBounce { onQuickScreenOcr() }
                ) {
                    Text(
                        text = "Scan Text (OCR)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
                val torchOn = deviceState?.flashlightOn == true
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (torchOn) WarmAmber.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .pressBounce { onToggleFlashlight() }
                ) {
                    Text(
                        text = if (torchOn) "Torch: ON" else "Torch: OFF",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (torchOn) WarmAmber else MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
            }

            Text("Window Control", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    "snap_left" to "Split",
                    "switch_window" to "Switch",
                    "minimize_window" to "Minimize",
                    "close_window" to "Close"
                ).forEach { (action, label) ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .weight(1f)
                            .pressBounce { onWindowQuickAction(action) }
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (action == "close_window") SoftCoral else MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            modifier = Modifier.padding(vertical = 11.dp)
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.78f),
                modifier = Modifier
                    .fillMaxWidth()
                    .pressBounce { onOpenAutomationStudio() }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Automation Studio",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = if (ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL) {
                                "Calls · Messages · Reels · Auto-Scroll · Notif Replies · 8 toggles"
                            } else {
                                "Play-Safe Calls · Drafts · Friend Aliases · Reels Launch"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                        )
                    }
                    Text(
                        text = "Open",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun MemoryToastPill(
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    val memUndoable by ai.skydive.agent.core.MemoryStore.lastUndoable.collectAsState()
    var dismissedKey by remember { mutableStateOf<String?>(null) }
    var undoneNotice by remember { mutableStateOf<String?>(null) }

    val active = memUndoable?.takeIf { !it.undone && it.error.isBlank() && it.key != dismissedKey }
    AnimatedVisibility(
        visible = active != null || undoneNotice != null,
        enter = fadeIn(tween(220)),
        exit = fadeOut(tween(180)),
        modifier = modifier
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            border = BorderStroke(1.dp, Color(0xFF8B5CF6).copy(alpha = 0.42f)),
            modifier = Modifier.fillMaxWidth(0.96f)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = "Memory",
                    tint = Color(0xFF8B5CF6),
                    modifier = Modifier.size(15.dp)
                )
                if (active != null) {
                    val verb = when (active.action) {
                        "deleted" -> "Removed"
                        "updated" -> "Updated"
                        else -> "Saved"
                    }
                    Text(
                        text = "$verb in memory · ${active.description.ifBlank { active.id }.take(28)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = {
                            val res = ai.skydive.agent.core.MemoryStore.undo(ctx, active.key)
                            dismissedKey = active.key
                            undoneNotice = if (res != null) "Undid memory change" else null
                        },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) {
                        Text(
                            text = "Undo",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF8B5CF6)
                        )
                    }
                    IconButton(
                        onClick = { dismissedKey = active.key },
                        modifier = Modifier.size(22.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Dismiss",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                } else if (undoneNotice != null) {
                    LaunchedEffect(undoneNotice) {
                        delay(1800L)
                        undoneNotice = null
                    }
                    Text(
                        text = undoneNotice.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeCompanion(
    orbState: VoiceOrbState,
    isPaused: Boolean,
    motionEnabled: Boolean,
    characterId: String,
    ringColor: Color,
    sessionState: ai.skydive.agent.voice.JarvisSessionState,
    greetingText: String?,
    tapBounceCount: Int
) {
    val moving = motionEnabled && !isPaused
    val micLevel = if (moving && orbState == VoiceOrbState.LISTENING) {
        McpState.micRmsDb.collectAsState().value
    } else 0f
    val speakAmp = if (moving && orbState == VoiceOrbState.SPEAKING) {
        McpState.speakAmplitude.collectAsState().value
    } else 0f
    val activeAudioLevel = maxOf(micLevel, speakAmp)
    JarvisRobotCompanion(
        modifier = Modifier.size(256.dp),
        characterId = characterId,
        mode = if (isPaused) AgentMode.PAUSE else AgentMode.ACT,
        orbState = orbState,
        micRmsAmplitude = micLevel,
        speakAmplitude = speakAmp,
        greetingLabel = greetingText,
        showStatusJewel = false,
        bounceTrigger = tapBounceCount,
        animate = moving
    )
}

@Composable
private fun LivingVoiceOrbPanel(
    orbState: VoiceOrbState,
    caption: String,
    brainLive: Boolean,
    agentConnected: Boolean,
    isPaused: Boolean,
    motionEnabled: Boolean,
    agentMode: AgentMode = AgentMode.ACT,
    characterId: String,
    activity: List<ActivityLogEntry> = emptyList(),
    onToggleOrb: () -> Unit,
    onInterrupt: () -> Unit = onToggleOrb,
    onStopSession: () -> Unit = {},
    onQuickChip: (String) -> Unit = {},
    onQuickScreenOcr: () -> Unit = {},
    onOpenQuickTools: () -> Unit = {},
    onOpenMacros: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onSelectCharacter: (String) -> Unit = {}
) {
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { ai.skydive.agent.core.MemoryStore.listAll(ctx.applicationContext) }
        ExplicitVaultStore.getInstance(ctx).hydrateInBackgroundIfNeeded()
    }
    val liteRtState by OnDeviceLiteRtBrain.state.collectAsState()
    val sessionState by ai.skydive.agent.voice.JarvisSessionManager.state.collectAsState()
    val activeBrainText = remember(brainLive, agentConnected, liteRtState.loadedModel, liteRtState.activeBackend) {
        QwenLocalHub.describeActiveBrain(ctx, brainLive)
    }
    val activeVoiceText = remember {
        AgentPrefs.frontendVoiceSummary(ctx)
    }
    val voiceLangPref by McpState.voiceLanguage.collectAsState()
    val shortLangTag = when (voiceLangPref) {
        VoiceLanguagePref.AUTO -> "AUTO"
        VoiceLanguagePref.EN_IN -> "EN"
        VoiceLanguagePref.HI_IN -> "HI"
    }
    val ownerFirstName = remember {
        AgentPrefs.getUserName(ctx).trim().split(Regex("\\s+")).firstOrNull().orEmpty()
    }

    val isDarkStudio = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val sessionActive = sessionState != ai.skydive.agent.voice.JarvisSessionState.IDLE &&
        sessionState != ai.skydive.agent.voice.JarvisSessionState.STOPPED

    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // 1. Clean single-line engine status pill: always shows Brain · Voice · Language + live connection state
        val statusColor = if (brainLive) Color(0xFF259969) else Color(0xFFCA5858)
        val statusBadge = if (isPaused) "Paused" else shortLangTag
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StudioTelemetryPill(
                    label = if(brainLive) "AntiGem connected" else "AntiGem disconnected",
                    dotColor = statusColor,
                    monoBadge = statusBadge,
                    pulsing = brainLive && !isPaused,
                    onClick = onOpenSettings,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            MemoryToastPill()
        }

        // 2. Clean, airy centered companion stage — Winged-Visor colors, zero heavy boxy card clutter!
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.weight(1f)
        ) {
            var tapBounceCount by remember { mutableStateOf(0) }
            val greetingText = when {
                isPaused -> null
                orbState == VoiceOrbState.IDLE -> if (ownerFirstName.isNotEmpty()) "Hi $ownerFirstName!" else "Hi!"
                orbState == VoiceOrbState.LISTENING -> "I'm here"
                else -> null
            }
            val ringColor by animateColorAsState(
                targetValue = when {
                    isPaused -> WarmAmber
                    orbState == VoiceOrbState.LISTENING -> SoftGreen
                    orbState == VoiceOrbState.THINKING -> WingedVisorTokens.ThinkingIris
                    orbState == VoiceOrbState.SPEAKING -> WingedVisorTokens.FrostedSkyCyan
                    else -> MaterialTheme.colorScheme.primary
                },
                label = "studio_ring_color"
            )
            val primaryHeroAction = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                tapBounceCount++
                if (sessionState == ai.skydive.agent.voice.JarvisSessionState.SPEAKING ||
                    sessionState == ai.skydive.agent.voice.JarvisSessionState.PROCESSING ||
                    orbState == VoiceOrbState.SPEAKING
                ) {
                    onInterrupt()
                } else {
                    onToggleOrb()
                }
            }

            val characters = AgentPrefs.JARVIS_CHARACTERS
            val curCharIdx = characters.indexOfFirst { it.first == characterId }.coerceAtLeast(0)
            val curCharName = characters[curCharIdx].second
            var swipeAccum by remember { mutableStateOf(0f) }
            val stepChar = { delta: Int ->
                if (characters.isNotEmpty()) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    val next = characters[(curCharIdx + delta + characters.size) % characters.size]
                    onSelectCharacter(next.first)
                    tapBounceCount++
                }
            }
            val switchFlipRot by animateFloatAsState(
                targetValue = if (tapBounceCount % 2 == 0) 0f else 360f,
                animationSpec = spring(dampingRatio = 0.68f, stiffness = 260f),
                label = "char_3d_turn"
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .size(40.dp)
                        .pressBounce { stepChar(-1) }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowLeft,
                            contentDescription = "Previous character",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(252.dp)
                        .pointerInput(curCharIdx) {
                            detectHorizontalDragGestures(
                                onDragStart = { swipeAccum = 0f },
                                onHorizontalDrag = { _, dragAmount -> swipeAccum += dragAmount },
                                onDragEnd = {
                                    if (swipeAccum <= -55f) stepChar(1)
                                    else if (swipeAccum >= 55f) stepChar(-1)
                                    swipeAccum = 0f
                                },
                                onDragCancel = { swipeAccum = 0f }
                            )
                        }
                        .graphicsLayer {
                            rotationY = (swipeAccum * 0.12f).coerceIn(-18f, 18f) + (switchFlipRot - if (tapBounceCount % 2 == 0) 0f else 360f)
                            cameraDistance = 12f * density
                        }
                        .pressBounce(onClick = primaryHeroAction)
                ) {
                    AnimatedContent(
                        targetState = characterId,
                        transitionSpec = {
                            (fadeIn(tween(220)) + scaleIn(initialScale = 0.78f, animationSpec = spring(dampingRatio = 0.65f, stiffness = 320f))) togetherWith
                                (fadeOut(tween(140)) + scaleOut(targetScale = 0.78f, animationSpec = tween(140)))
                        },
                        label = "home_char_transition"
                    ) { shownId ->
                        HomeCompanion(orbState, isPaused, motionEnabled, shownId, ringColor, sessionState, greetingText, tapBounceCount)
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .size(40.dp)
                        .pressBounce { stepChar(1) }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowRight,
                            contentDescription = "Next character",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Sleek character position pill + dots (swipe or tap ‹ › to cycle!)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { stepChar(1) }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                characters.forEachIndexed { idx, _ ->
                    val active = idx == curCharIdx
                    Box(
                        modifier = Modifier
                            .size(width = if (active) 16.dp else 5.dp, height = 5.dp)
                            .clip(CircleShape)
                            .background(
                                if (active) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.30f)
                            )
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = curCharName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            AnimatedLiveCaptionCard(
                caption = caption,
                orbState = orbState,
                isPaused = isPaused,
                ownerName = ownerFirstName
            )

            Spacer(modifier = Modifier.height(18.dp))

            // 3. Single crisp Royal Cobalt / Cyan Call CTA (+ tiny Stop button only when session is active)
            val ctaColor by animateColorAsState(
                targetValue = when {
                    isPaused -> WarmAmber
                    orbState == VoiceOrbState.LISTENING -> SoftGreen
                    orbState == VoiceOrbState.THINKING -> Color(0xFF7C3AED)
                    orbState == VoiceOrbState.SPEAKING -> SoftCoral
                    isDarkStudio -> WingedVisorTokens.RoyalCobalt
                    else -> WingedVisorTokens.RoyalCobalt
                },
                label = "talk_cta_color"
            )
            val ctaIcon = when {
                isPaused -> Icons.Rounded.PlayArrow
                orbState == VoiceOrbState.LISTENING -> Icons.Rounded.Stop
                orbState == VoiceOrbState.THINKING -> Icons.Rounded.Psychology
                orbState == VoiceOrbState.SPEAKING -> Icons.Rounded.Stop
                else -> Icons.Rounded.Call
            }
            val ctaLabel = when {
                isPaused -> "Resume JARVIS AI"
                orbState == VoiceOrbState.LISTENING -> "Live · Tap to Open"
                orbState == VoiceOrbState.THINKING -> "Thinking… · Cancel"
                orbState == VoiceOrbState.SPEAKING -> "Interrupt"
                else -> "Talk to JARVIS AI"
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BorderBeamPill(
                    fillColor = ctaColor,
                    strokeWidth = 1.8.dp,
                    active = motionEnabled && !isPaused && orbState != VoiceOrbState.IDLE,
                    onClick = primaryHeroAction
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 26.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Icon(
                            imageVector = ctaIcon,
                            contentDescription = ctaLabel,
                            tint = Color.White,
                            modifier = Modifier.size(19.dp)
                        )
                        Text(
                            text = ctaLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White
                        )
                    }
                }

                if (sessionActive && !isPaused) {
                    Surface(
                        shape = CircleShape,
                        color = WingedVisorTokens.AlertCoral,
                        shadowElevation = 4.dp,
                        modifier = Modifier
                            .size(48.dp)
                            .pressBounce {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onStopSession()
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Stop,
                                contentDescription = "Stop Session",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }

        // Ultra-clean minimal home screen: zero bottom chip clutter — everything lives inside Settings!
        Spacer(modifier = Modifier.height(14.dp))
    }
}

/**
 * On-Device Macro & Routine Studio Tab — run built-in routines in 1 tap or build custom
 * multi-step routines triggered by tap, voice, or AntiGem MCP!
 */
@Composable
private fun MacroStudioPanel(
    macros: List<SkydiveMacro>,
    onRunMacro: (String) -> Unit,
    onSaveMacro: (String, String, List<String>, List<MacroStep>) -> Unit,
    onDeleteMacro: (String) -> Unit
) {
    var showBuilder by rememberSaveable { mutableStateOf(false) }
    var customName by rememberSaveable { mutableStateOf("") }
    var customTrigger by rememberSaveable { mutableStateOf("") }
    var customAppOrYt by rememberSaveable { mutableStateOf("") }
    var useYoutubeSearch by rememberSaveable { mutableStateOf(false) }
    var customVol by rememberSaveable { mutableStateOf("50") }
    var includeVol by rememberSaveable { mutableStateOf(true) }
    var includeDnd by rememberSaveable { mutableStateOf(false) }
    var includeTorch by rememberSaveable { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(vertical = 4.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Routines & Macros",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Run multi-step phone automations in 1 tap or by voice ($0 offline)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.pressBounce { showBuilder = !showBuilder }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "New Macro",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (showBuilder) "Close" else "New",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
        }

        if (showBuilder) {
            item {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Create Custom Routine",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        OutlinedTextField(
                            value = customName,
                            onValueChange = { customName = it },
                            placeholder = { Text("Routine name (e.g. Study Flow)") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = customTrigger,
                            onValueChange = { customTrigger = it },
                            placeholder = { Text("Voice trigger phrase (optional)") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChipPill("Volume", includeVol) { includeVol = !includeVol }
                            FilterChipPill("DND On", includeDnd) { includeDnd = !includeDnd }
                            FilterChipPill("Torch On", includeTorch) { includeTorch = !includeTorch }
                        }

                        if (includeVol) {
                            OutlinedTextField(
                                value = customVol,
                                onValueChange = { customVol = it.filter { ch -> ch.isDigit() }.take(3) },
                                placeholder = { Text("Volume % (0-100)") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChipPill("Launch App", !useYoutubeSearch) { useYoutubeSearch = false }
                            FilterChipPill("Play on YouTube", useYoutubeSearch) { useYoutubeSearch = true }
                        }

                        OutlinedTextField(
                            value = customAppOrYt,
                            onValueChange = { customAppOrYt = it },
                            placeholder = {
                                Text(
                                    if (useYoutubeSearch) "YouTube query (e.g. lofi beats)"
                                    else "App to open (e.g. Spotify, Chrome — optional)"
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                                .pressBounce(enabled = customName.isNotBlank()) {
                                    val builtSteps = buildList {
                                        if (includeDnd) {
                                            add(MacroStep("set_dnd", buildJsonObject { put("enabled", true) }, "DND On"))
                                        }
                                        if (includeTorch) {
                                            add(MacroStep("set_flashlight", buildJsonObject { put("enabled", true) }, "Torch On"))
                                        }
                                        if (includeVol) {
                                            val v = customVol.toIntOrNull()?.coerceIn(0, 100) ?: 50
                                            add(MacroStep("set_volume", buildJsonObject { put("level", v) }, "Volume $v%"))
                                        }
                                        val target = customAppOrYt.trim()
                                        if (target.isNotEmpty()) {
                                            if (useYoutubeSearch) {
                                                add(MacroStep("youtube_search", buildJsonObject { put("query", target); put("auto_play", true) }, "YouTube: $target"))
                                            } else {
                                                add(MacroStep("open_app", buildJsonObject { put("app", target) }, "Open $target"))
                                            }
                                        }
                                    }
                                    if (builtSteps.isNotEmpty()) {
                                        val desc = builtSteps.joinToString(" · ") { it.label.ifBlank { it.tool } }
                                        val triggers = listOfNotNull(
                                            customName.trim().lowercase(Locale.US),
                                            customTrigger.trim().lowercase(Locale.US).takeIf { it.isNotEmpty() }
                                        )
                                        onSaveMacro(customName.trim(), desc, triggers, builtSteps)
                                        customName = ""
                                        customTrigger = ""
                                        customAppOrYt = ""
                                        showBuilder = false
                                    }
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = "Save Routine",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            }
                        }
                    }
                }
            }
        }

        items(macros, key = { it.id }) { macro ->
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.42f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = macro.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Text(
                                    text = "${macro.steps.size} steps",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = macro.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (macro.triggers.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Say: \"${macro.triggers.first()}\"",
                                style = MaterialTheme.typography.labelMedium,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    if (!macro.builtIn) {
                        IconButton(
                            onClick = { onDeleteMacro(macro.id) },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = "Delete macro",
                                tint = SoftCoral,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = SoftGreen.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, SoftGreen.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .size(44.dp)
                            .pressBounce { onRunMacro(macro.id) }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Run ${macro.name}",
                                tint = SoftGreen,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterChipPill(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f) else Color.Transparent
        ),
        modifier = Modifier.pressBounce(onClick = onClick)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun CaptionEqualizer(orbState: VoiceOrbState, color: Color) {
    val mic = if (orbState == VoiceOrbState.LISTENING) McpState.micRmsDb.collectAsState() else null
    val eqTransition = rememberInfiniteTransition(label = "caption_eq")
    val eqPhase = eqTransition.animateFloat(
        initialValue = 0f,
        targetValue = 6.28318f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
        label = "eq_phase"
    )

    // Keep the footprint fixed and animate only drawing, never text measurement or layout.
    Canvas(Modifier.size(16.dp, 12.dp)) {
        val barWidth = 2.5.dp.toPx()
        for (i in 0 until 4) {
            val wave = kotlin.math.abs(kotlin.math.sin(eqPhase.value + i * 0.95f))
            val height = when (orbState) {
                VoiceOrbState.LISTENING -> 3f + wave * 5f + (mic?.value ?: 0f) * 5f
                VoiceOrbState.SPEAKING -> 3f + wave * 8f
                else -> 3f + wave * 4f
            }.coerceIn(3f, 11f).dp.toPx()
            drawRoundRect(
                color = color,
                topLeft = androidx.compose.ui.geometry.Offset(i * 4.5.dp.toPx(), (size.height - height) / 2f),
                size = androidx.compose.ui.geometry.Size(barWidth, height),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth / 2f)
            )
        }
    }
}

@Composable
private fun AnimatedLiveCaptionCard(
    caption: String,
    orbState: VoiceOrbState,
    isPaused: Boolean,
    ownerName: String = ""
) {
    val activeState = !isPaused && orbState != VoiceOrbState.IDLE
    val dotColor = when {
        isPaused -> WarmAmber
        orbState == VoiceOrbState.LISTENING -> SoftGreen
        orbState == VoiceOrbState.THINKING -> Color(0xFF8B5CF6)
        orbState == VoiceOrbState.SPEAKING -> Color(0xFF00B8E6)
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    }
    val stateLabel = when {
        isPaused -> "Paused"
        orbState == VoiceOrbState.LISTENING -> "I'm listening"
        orbState == VoiceOrbState.THINKING -> "Thinking"
        orbState == VoiceOrbState.SPEAKING -> "JARVIS AI is speaking"
        else -> if (ownerName.isNotEmpty()) "Here for you, $ownerName" else "Your personal assistant"
    }
    val offlineText by ai.skydive.agent.brain.HybridJarvisBrain.streamingReply.collectAsState()
    val thinkingStage = if (orbState == VoiceOrbState.THINKING && !isPaused) {
        rememberThinkingStageCaption(active = true)
    } else ""
    val displayCaption = when {
        orbState == VoiceOrbState.THINKING && !isPaused -> offlineText.ifBlank { thinkingStage }
        orbState == VoiceOrbState.IDLE && !isPaused && (caption.isBlank() || caption.equals("Tap to talk anytime", ignoreCase = true) || caption.equals("Jarvis ready", ignoreCase = true) || caption.equals("JARVIS AI ready", ignoreCase = true)) ->
            if (ownerName.isNotEmpty()) "Ask anything, $ownerName — I remember your context." else "Ask anything — I remember your context."
        else -> caption
    }

    // Smooth word-by-word kinetic subtitle reveal synced to new captions when active/speaking
    val words = remember(displayCaption) {
        displayCaption.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    }
    var visibleWordCount by remember(displayCaption) {
        mutableStateOf(if (orbState == VoiceOrbState.SPEAKING && words.size > 1) 1 else words.size)
    }
    LaunchedEffect(displayCaption, orbState) {
        if (orbState == VoiceOrbState.SPEAKING && words.size > 1) {
            visibleWordCount = 1
            val perWordMs = (2400L / words.size.coerceAtLeast(1)).coerceIn(32L, 120L)
            for (i in 2..words.size) {
                delay(perWordMs)
                visibleWordCount = i
            }
        } else {
            visibleWordCount = words.size
        }
    }

    val cardBg by animateColorAsState(
        targetValue = if (activeState) {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
        },
        label = "caption_bg"
    )
    val cardBorder by animateColorAsState(
        targetValue = if (activeState) {
            dotColor.copy(alpha = 0.42f)
        } else {
            MaterialTheme.colorScheme.outline.copy(alpha = 0.18f)
        },
        label = "caption_border"
    )

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = cardBg,
        border = BorderStroke(1.dp, cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp)
            .height(92.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // Subtle assistant status header + micro audio bars
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Text(
                    text = stateLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (activeState) dotColor else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!isPaused && (orbState == VoiceOrbState.SPEAKING || orbState == VoiceOrbState.LISTENING || orbState == VoiceOrbState.THINKING)) {
                    CaptionEqualizer(orbState, dotColor)
                }
            }

            Spacer(modifier = Modifier.height(5.dp))

            // Rolling kinetic window keeps latest 14 spoken words crisp with zero ghosting
            val shownWords = remember(words, visibleWordCount) {
                val safeCount = visibleWordCount.coerceIn(0, words.size)
                words.subList((safeCount - 14).coerceAtLeast(0), safeCount)
            }
            val annotated = buildAnnotatedString {
                shownWords.forEachIndexed { idx, word ->
                    val isNewest = orbState == VoiceOrbState.SPEAKING && idx == shownWords.lastIndex && visibleWordCount < words.size
                    withStyle(
                        SpanStyle(
                            color = if (isNewest) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            fontWeight = if (isNewest) FontWeight.SemiBold else FontWeight.Medium
                        )
                    ) {
                        append(word)
                    }
                    if (idx != shownWords.lastIndex) append(" ")
                }
            }
            Text(
                text = annotated,
                style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 20.sp
            )
        }
    }
}

@Composable
private fun RichExplanationBubbleCard(
    card: RichExplanationCard,
    onReadAloud: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val allWords = remember(card.summary) {
        card.summary.split(Regex("(?<=\\s)"))
    }
    var shownChunks by remember(card.title, card.summary) {
        mutableStateOf(if (allWords.size > 6) 1 else allWords.size)
    }
    LaunchedEffect(card.title, card.summary) {
        if (allWords.size > 6) {
            val step = (allWords.size / 26).coerceAtLeast(1)
            var idx = step
            while (idx < allWords.size) {
                delay(28L)
                shownChunks = idx
                idx += step
            }
            shownChunks = allWords.size
        } else {
            shownChunks = allWords.size
        }
    }
    val revealedText = remember(allWords, shownChunks) {
        allWords.take(shownChunks.coerceIn(0, allWords.size)).joinToString("")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (card.images.isNotEmpty()) {
            val hero = card.images.first()
            var heroBmp by remember(hero.url) { mutableStateOf<Bitmap?>(RichExplanationHub.getCachedBitmap(hero.url)) }
            LaunchedEffect(hero.url) {
                if (heroBmp == null) {
                    heroBmp = withContext(Dispatchers.IO) { RichExplanationHub.loadBitmap(hero.url, maxDimPx = 800) }
                }
            }
            if (heroBmp != null) {
                Image(
                    bitmap = heroBmp!!.asImageBitmap(),
                    contentDescription = hero.caption,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(172.dp)
                        .clip(RoundedCornerShape(14.dp))
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Loading photo…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = card.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (card.subtitle.isNotBlank()) {
                Text(
                    text = card.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        if (card.highlights.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(card.highlights) { pill ->
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                    ) {
                        Text(
                            text = pill,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }

        Text(
            text = revealedText,
            style = MaterialTheme.typography.bodyMedium,
            lineHeight = 21.sp,
            color = MaterialTheme.colorScheme.onSurface
        )

        if (card.images.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(card.images.drop(1)) { media ->
                    var thumbBmp by remember(media.url) { mutableStateOf<Bitmap?>(RichExplanationHub.getCachedBitmap(media.url)) }
                    LaunchedEffect(media.url) {
                        if (thumbBmp == null) {
                            thumbBmp = withContext(Dispatchers.IO) { RichExplanationHub.loadBitmap(media.url, maxDimPx = 420) }
                        }
                    }
                    Column(
                        modifier = Modifier.width(124.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        if (thumbBmp != null) {
                            Image(
                                bitmap = thumbBmp!!.asImageBitmap(),
                                contentDescription = media.caption,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(78.dp)
                                    .clip(RoundedCornerShape(10.dp))
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(78.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                            )
                        }
                        Text(
                            text = media.caption,
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 9.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                    modifier = Modifier.pressBounce { onReadAloud(card.spokenSummary.ifBlank { card.title }) }
                ) {
                    Text(
                        text = "▶ Listen",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                    modifier = Modifier.pressBounce {
                        McpState.setHoloDossier(HoloSceneParser.fromRichCard(card))
                    }
                ) {
                    Text(
                        text = "◈ Glass HUD",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            if (card.sourceUrl.startsWith("https://")) {
                Text(
                    text = "Read full article →",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.pressBounce {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(card.sourceUrl))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                )
            }
        }
    }
}

@Composable
fun RestrictedSettingsGuideDialog(
    onOpenAppInfo: () -> Unit,
    onOpenTargetSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var showPowerUserTab by remember { mutableStateOf(false) }
    var copiedAdb by remember { mutableStateOf(false) }
    val adbCmd = "adb install -r -t Jarvis-AI-v${ai.skydive.agent.BuildConfig.VERSION_NAME}.apk"

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "Enable Screen Control (Android 13–16)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "Android locks Accessibility for APK downloads until you allow restricted settings once. JARVIS AI auto-hides its floating overlay so nothing blocks taps.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (!showPowerUserTab) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.weight(1f).pressBounce { showPowerUserTab = false }
                    ) {
                        Text(
                            "3-Step Unlock",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (!showPowerUserTab) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (showPowerUserTab) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.weight(1f).pressBounce { showPowerUserTab = true }
                    ) {
                        Text(
                            "Zero Restriction",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (showPowerUserTab) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                }

                if (!showPowerUserTab) {
                    // Step 1: Must trigger Android's Restricted dialog once so the ⋮ option appears!
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("1. Tap the greyed-out switch FIRST", style = MaterialTheme.typography.labelLarge)
                            Text(
                                "Open Accessibility (on Oppo/Realme/OnePlus: Settings → Additional settings → Accessibility → Downloaded apps) → tap JARVIS AI Screen Control once so Android shows 'Restricted setting' or 'App was denied access'. That unlocks the hidden ⋮ menu in App Info.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            TextButton(
                                onClick = onOpenTargetSettings,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                            ) { Text("Open Screen Control →") }
                        }
                    }

                    // Step 2: Direct App Info shortcut + mini visual mockup of the top-right ⋮ menu
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("2. App Info → ⋮ → Allow restricted", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
                                ) {
                                    Text(
                                        "⋮",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 1.dp)
                                    )
                                }
                            }
                            Text(
                                "Tap 'Open App Info' → tap ⋮ (top-right) → choose 'Allow restricted settings' → confirm your PIN or fingerprint. On Android 15/16, if ⋮ is missing, check inside App Info → Permissions, or tap Force Stop and reopen App Info.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            TextButton(
                                onClick = onOpenAppInfo,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                            ) { Text("Open App Info →") }
                        }
                    }

                    // Step 3: Turn it ON
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = SoftGreen.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, SoftGreen.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("3. Return & switch JARVIS AI ON", style = MaterialTheme.typography.labelLarge, color = SoftGreen)
                            Text(
                                "Go back to Screen Control → JARVIS AI Screen Control → toggle ON.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Option A · Android 15/16 (If ⋮ is completely hidden)", style = MaterialTheme.typography.labelLarge)
                            Text(
                                "On some OnePlus, Oppo, Realme, Vivo & Xiaomi Android 15/16 phones, raw APK installs hide the ⋮ button. Uninstall JARVIS AI, install 'APKMirror Installer' or 'SAI (Split APKs Installer)' from Google Play, then install the Jarvis AI APK through it — Android unlocks Screen Control cleanly!",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Option B · Install via ADB (No Restriction)", style = MaterialTheme.typography.labelLarge)
                            Text(
                                "Developer ADB installs aren't flagged by Android 13+ Restricted Settings:",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    adbCmd,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                            TextButton(
                                onClick = {
                                    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("ADB Install", adbCmd))
                                    copiedAdb = true
                                },
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                            ) {
                                Text(if (copiedAdb) "Copied command ✓" else "Copy ADB Command")
                            }
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = SoftGreen.copy(alpha = 0.12f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("Option C · Play-Safe Voice Edition", style = MaterialTheme.typography.labelLarge, color = SoftGreen)
                            Text(
                                "Install the Voice-only edition (or publish via Google Play) — uses zero Accessibility permissions, so Android never blocks it.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onOpenTargetSettings() }) {
                Text("1. Open Screen Control")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun AssistantThinkingBubble() {
    DeepDiveThinkingIndicator(label = "Thinking")
}

@Composable
private fun DirectChatPanel(
    messages: List<ChatTimelineItem>,
    quickChips: List<String>,
    draftText: String,
    isThinking: Boolean = false,
    onDraftChange: (String) -> Unit,
    onClearChat: () -> Unit = {},
    onReadAloud: (String) -> Unit = {},
    onSend: (String) -> Unit
) {
    val listState = rememberLazyListState()
    val timeFmt = remember { SimpleDateFormat("h:mm a", Locale.US) }

    val offlineText by ai.skydive.agent.brain.HybridJarvisBrain.streamingReply.collectAsState()
    val appContext = LocalContext.current.applicationContext
    val activeDossier by McpState.holoDossier.collectAsState()
    val activeLesson by ai.skydive.agent.education.VisualLessonState.lesson.collectAsState()
    val briefing = activeDossier?.brief?.takeIf { it.presentable }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(briefing?.id, activeLesson?.id) {
        if (briefing != null || activeLesson != null) focusManager.clearFocus()
    }
    LaunchedEffect(messages.size, isThinking, briefing?.id, activeLesson?.id) {
        if (briefing != null || activeLesson != null) return@LaunchedEffect
        val target = if (isThinking) messages.size else messages.size - 1
        if (target >= 0) {
            listState.animateScrollToItem(target)
        }
    }

    val isDarkStudio = MaterialTheme.colorScheme.background.luminance() < 0.45f
    Column(modifier = Modifier.fillMaxSize()) {
        if (activeLesson != null) {
            VisualLessonPanel(
                lesson = activeLesson!!,
                darkMode = isDarkStudio,
                modifier = Modifier.fillMaxWidth().weight(1f),
                onSpeakCard = { line -> McpState.speakFastOnly(line) },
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
        } else if (briefing != null) {
            ai.skydive.agent.overlay.BriefingPanel(briefing,isDarkStudio,Modifier.fillMaxWidth().weight(1f))
        } else if (messages.isEmpty() && !isThinking) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                LiquidGlassSurface(
                    shape = RoundedCornerShape(24.dp),
                    shadowElevation = 8.dp,
                    darkMode = isDarkStudio,
                    modifier = Modifier.size(64.dp)
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = "JARVIS AI",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Ready whenever you are",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Run macros, scan screen OCR, project research holograms, set timers, or chat naturally.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 24.dp)
                )
            }
        } else {
            var reportTargetId by remember { mutableStateOf<String?>(null) }
            var hiddenFlaggedIds by remember { mutableStateOf(setOf<String>()) }
            if (reportTargetId != null) {
                val targetId = reportTargetId!!
                ReportAiResponseDialog(
                    onDismiss = { reportTargetId = null },
                    onReported = { _, hide ->
                        if (hide) hiddenFlaggedIds = hiddenFlaggedIds + targetId
                    }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onClearChat) {
                    Text("Clear chat", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(messages, key = { it.id }) { msg ->
                    val isUser = msg.sender == "user"
                    var appeared by remember(msg.id) { mutableStateOf(false) }
                    LaunchedEffect(msg.id) { appeared = true }
                    val enterAlpha by animateFloatAsState(
                        targetValue = if (appeared) 1f else 0f,
                        animationSpec = tween(260, easing = FastOutSlowInEasing),
                        label = "bubble_alpha"
                    )
                    val enterLift by animateFloatAsState(
                        targetValue = if (appeared) 0f else 18f,
                        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
                        label = "bubble_lift"
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                alpha = enterAlpha
                                translationY = enterLift
                            }
                            .padding(
                                start = if (isUser) 40.dp else 0.dp,
                                end = if (isUser) 0.dp else 40.dp
                            ),
                        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
                    ) {
                        if (!isUser) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier.padding(start = 6.dp, bottom = 3.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(SoftGreen)
                                )
                                Text(
                                    text = "JARVIS AI",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    imageVector = androidx.compose.material.icons.Icons.Rounded.Flag,
                                    contentDescription = "Report AI response",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clickable { reportTargetId = msg.id }
                                )
                            }
                        }
                        val bubbleShape = RoundedCornerShape(
                            topStart = 20.dp,
                            topEnd = 20.dp,
                            bottomStart = if (isUser) 20.dp else 6.dp,
                            bottomEnd = if (isUser) 6.dp else 20.dp
                        )
                        if (isUser) {
                            Surface(
                                shape = bubbleShape,
                                color = MaterialTheme.colorScheme.primary,
                                shadowElevation = 4.dp,
                                modifier = Modifier.widthIn(max = if (msg.richCard != null) 340.dp else 300.dp)
                            ) {
                                if (msg.richCard != null) {
                                    RichExplanationBubbleCard(
                                        card = msg.richCard,
                                        onReadAloud = onReadAloud
                                    )
                                } else {
                                    Text(
                                        text = msg.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        lineHeight = 20.sp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                    )
                                }
                            }
                        } else {
                            LiquidGlassSurface(
                                shape = bubbleShape,
                                shadowElevation = 4.dp,
                                darkMode = isDarkStudio,
                                modifier = Modifier.widthIn(max = if (msg.richCard != null) 340.dp else 300.dp)
                            ) {
                                if (msg.id in hiddenFlaggedIds) {
                                    Text(
                                        text = "Response hidden after report.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                    )
                                } else if (msg.richCard != null) {
                                    RichExplanationBubbleCard(
                                        card = msg.richCard,
                                        onReadAloud = onReadAloud
                                    )
                                } else {
                                    Text(
                                        text = msg.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        lineHeight = 20.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = timeFmt.format(Date(msg.timestampMs)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (isThinking) {
                    item(key = "assistant_typing") {
                        if (offlineText.isBlank()) AssistantThinkingBubble()
                        else Text(offlineText, modifier = Modifier.fillMaxWidth().padding(12.dp),
                            style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }

        MemoryToastPill(modifier = Modifier.padding(top = 4.dp))

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            items(quickChips) { chip ->
                StudioGlassChip(
                    label = chip,
                    icon = Icons.Rounded.AutoAwesome,
                    accent = MaterialTheme.colorScheme.primary,
                    onClick = { onSend(chip) }
                )
            }
        }

        // SoloDive One-Task Model Picker: pin Qwen / Cloud / AntiGem for the next message only (auto-resets to Auto!)
        val oneTaskModel by ai.skydive.agent.control.ExecutionControlGate.oneTaskModel.collectAsState()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Next turn:",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 2.dp)
            )
            for (opt in ai.skydive.agent.control.OneTaskModelOverride.entries) {
                val active = oneTaskModel == opt
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent,
                    border = BorderStroke(
                        1.dp,
                        if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                        else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                    ),
                    modifier = Modifier.pressBounce {
                        ai.skydive.agent.control.ExecutionControlGate.selectOneTaskModel(opt)
                        if (opt == ai.skydive.agent.control.OneTaskModelOverride.QWEN_LOCAL)
                            OnDeviceLiteRtBrain.prepareOffline(appContext)
                    }
                ) {
                    Text(
                        text = opt.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        val canSend = draftText.isNotBlank()
        val sendBg by animateColorAsState(
            targetValue = if (canSend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
            label = "send_btn_bg"
        )
        LiquidGlassSurface(
            shape = RoundedCornerShape(30.dp),
            shadowElevation = 10.dp,
            darkMode = isDarkStudio,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = draftText,
                    onValueChange = onDraftChange,
                    placeholder = { Text("Ask JARVIS AI anything…") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = { if (canSend) onSend(draftText) }
                    ),
                    shape = RoundedCornerShape(26.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent
                    ),
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = CircleShape,
                    color = sendBg,
                    shadowElevation = if (canSend) 4.dp else 0.dp,
                    modifier = Modifier
                        .size(46.dp)
                        .pressBounce(enabled = canSend) { onSend(draftText) }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "Send",
                            tint = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        }
    }
}
