package ai.skydive.agent.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.core.RelationshipBond
import ai.skydive.agent.service.VoiceOrbState
import ai.skydive.agent.ui.theme.SoftCoral
import ai.skydive.agent.ui.theme.SoftGreen
import ai.skydive.agent.ui.theme.pressBounce
import ai.skydive.agent.voice.DetectedKeyKind
import ai.skydive.agent.voice.SmartVoiceKeyHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DeepDiveEasyOnboardingScreen(
    micGranted: Boolean,
    characterId: String,
    onRequestMic: () -> Unit,
    onSelectCharacter: (String) -> Unit,
    onFinish: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.45f

    var nameInput by rememberSaveable { mutableStateOf(AgentPrefs.getUserName(context)) }
    var selectedBond by remember { mutableStateOf(AgentPrefs.getRelationshipBond(context)) }
    var keyInput by rememberSaveable { mutableStateOf("") }
    var lastCheckedKey by remember { mutableStateOf("") }
    var keyBusy by remember { mutableStateOf(false) }
    var keyStatus by remember { mutableStateOf<String?>(null) }
    var keyIsError by remember { mutableStateOf(false) }
    var keyConnected by remember {
        mutableStateOf(
            AgentPrefs.hasLiveHybridBrainConfigured(context) || AgentPrefs.hasCartesiaConfigured(context)
        )
    }

    fun connectKey(raw: String) {
        val cleaned = SmartVoiceKeyHub.cleanPastedKey(raw)
        if (cleaned.isEmpty() || keyBusy || cleaned == lastCheckedKey) return
        val kind = SmartVoiceKeyHub.detectProvider(cleaned)
        if (kind == DetectedKeyKind.UNKNOWN) {
            keyIsError = true
            keyStatus = "Paste a free Google AI Studio key (AIza… / AQ.…) or Cartesia key (sk_car_…)."
            return
        }
        lastCheckedKey = cleaned
        keyBusy = true
        keyIsError = false
        keyStatus = "Connecting ${kind.label}…"
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                SmartVoiceKeyHub.verifyAndLoadSpeakers(context, cleaned)
            }
            keyBusy = false
            keyIsError = !res.ok
            if (res.ok) {
                if (res.needsVoicePick && res.speakers.isNotEmpty()) {
                    val defaultSpeaker = res.speakers.firstOrNull { it.id == AgentPrefs.DEFAULT_GEMINI_VOICE }
                        ?: res.speakers.first()
                    SmartVoiceKeyHub.applyAndActivateSelection(context, cleaned, defaultSpeaker)
                    keyStatus = "Ready with ${kind.label} (${defaultSpeaker.name})! Change voice anytime in Settings."
                } else {
                    keyStatus = res.message
                }
                keyConnected = true
                keyInput = ""
            } else {
                keyStatus = res.message
            }
        }
    }

    LaunchedEffect(keyInput) {
        val cleaned = SmartVoiceKeyHub.cleanPastedKey(keyInput)
        if (SmartVoiceKeyHub.detectProvider(cleaned) != DetectedKeyKind.UNKNOWN && cleaned != lastCheckedKey) {
            connectKey(cleaned)
        }
    }

    LiquidAuroraStudioBackdrop(modifier = Modifier.fillMaxSize(), darkMode = isDark) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 22.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Spacer(modifier = Modifier.height(6.dp))

                JarvisRobotCompanion(
                    modifier = Modifier.size(144.dp),
                    characterId = characterId,
                    orbState = if (keyBusy) VoiceOrbState.THINKING else VoiceOrbState.IDLE,
                    greetingLabel = if (nameInput.isNotBlank()) "Hi ${nameInput.trim().substringBefore(' ')}!" else "Hi!",
                    showStatusJewel = false
                )

                Text(
                    text = "Welcome to JARVIS AI",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "Talk, ask questions or control your phone. Choose what you want to set up now.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 10.dp)
                )

                // Step 1: Warm Personal Identity + Bond
                LiquidGlassSurface(
                    shape = RoundedCornerShape(22.dp),
                    darkMode = isDark,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = nameInput,
                            onValueChange = {
                                nameInput = it
                                AgentPrefs.setUserName(context, it)
                            },
                            label = { Text("What should I call you? (optional)") },
                            placeholder = { Text("e.g. Balaram Reddy, Priya, Alex") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Text(
                            text = "How should JARVIS AI talk with you?",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(RelationshipBond.entries) { bond ->
                                val active = selectedBond == bond
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.pressBounce {
                                        selectedBond = bond
                                        AgentPrefs.setRelationshipBond(context, bond)
                                    }
                                ) {
                                    Text(
                                        text = bond.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Step 2: Single Safe Permission (Microphone ONLY — never blocked by Android 13-16)
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        1.dp,
                        if (micGranted) SoftGreen.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .pressBounce { if (!micGranted) onRequestMic() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = if (micGranted) Icons.Rounded.CheckCircle else Icons.Rounded.Mic,
                            contentDescription = "Microphone",
                            tint = if (micGranted) SoftGreen else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (micGranted) "Microphone Ready" else "Allow Microphone",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (micGranted) "You can talk in Nepali, Hindi, English, or any language."
                                else "1-tap normal permission — zero restricted settings needed.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                ImportantContactsCard()

                // Step 3: Optional 1-Tap Free AI Key (Auto-detects Google AI Studio / Cartesia)
                LiquidGlassSurface(
                    shape = RoundedCornerShape(22.dp),
                    darkMode = isDark,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (keyConnected) "Live AI Brain Connected" else "Connect online AI (optional)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (keyConnected) SoftGreen else MaterialTheme.colorScheme.onSurface
                            )
                            if (keyConnected) {
                                Icon(
                                    Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = SoftGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        OutlinedTextField(
                            value = keyInput,
                            onValueChange = { keyInput = it },
                            label = { Text("Paste Google AI Studio or Cartesia key") },
                            placeholder = { Text("AIza… / AQ.… / sk_car_…") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.pressBounce {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                    if (clip.isNotBlank()) {
                                        keyInput = clip
                                        connectKey(clip)
                                    } else {
                                        keyIsError = true
                                        keyStatus = "Copy your key first, then tap Paste."
                                    }
                                }
                            ) {
                                Text(
                                    text = "Paste Key",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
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
                                    text = "Get Gemini key",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                        AnimatedVisibility(visible = !keyStatus.isNullOrBlank()) {
                            Text(
                                text = keyStatus.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (keyIsError) SoftCoral else SoftGreen
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Primary Human CTA — Zero Friction
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.primary,
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .pressBounce {
                            if (!micGranted) {
                                onRequestMic()
                            } else {
                                AgentPrefs.setSetupComplete(context, true)
                                AgentPrefs.setPermissionsCompletedOnce(context, true)
                                AgentPrefs.setVoiceSetupDoneOnce(context, true)
                                onFinish()
                            }
                        }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = if (!micGranted) "Allow Microphone & Start" else "Start Talking to JARVIS AI",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
                if (!micGranted) {
                    TextButton(onClick = {
                        AgentPrefs.setSetupComplete(context, true)
                        AgentPrefs.setVoiceSetupDoneOnce(context, true)
                        onFinish()
                    }) {
                        Text(
                            "Continue in Chat Only",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
