package ai.skydive.agent.ui

import ai.skydive.agent.BuildConfig
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.capabilities.ContactsAndCommsHub
import ai.skydive.agent.capabilities.SystemSettingsHub
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.core.AutomationFeature
import ai.skydive.agent.core.AutomationSettings
import ai.skydive.agent.core.PendingConfirmation
import ai.skydive.agent.overlay.OverlayService
import ai.skydive.agent.permissions.PermissionChecker
import ai.skydive.agent.service.McpState
import ai.skydive.agent.service.NotificationSnapshot
import ai.skydive.agent.service.SkydiveNotificationService
import ai.skydive.agent.ui.theme.SoftGreen
import ai.skydive.agent.ui.theme.WarmAmber
import ai.skydive.agent.ui.theme.pressBounce
import android.Manifest
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwipeVertical
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutomationStudioSheet(
    onOpenPermissions: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val uiScope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isFullBuild = BuildConfig.ENABLE_SCREEN_CONTROL

    val revision by McpState.automationRevision.collectAsState()
    val autoScrollRunning by McpState.autoScrollRunning.collectAsState()
    val reelsRunning by McpState.reelsAutoScrollRunning.collectAsState()
    val adsSkippedCount by McpState.adsSkippedCount.collectAsState()
    val accessibilityConnected by McpState.accessibilityConnected.collectAsState()

    var localTick by remember { mutableIntStateOf(0) }
    val toggleStates = remember(revision, localTick) { AutomationSettings.snapshotMap(context) }

    var scrollIntervalMs by remember(revision, localTick) {
        mutableLongStateOf(AutomationSettings.getAutoScrollIntervalMs(context))
    }
    var scrollDirection by remember(revision, localTick) {
        mutableStateOf(AutomationSettings.getAutoScrollDirection(context))
    }
    var selectedReelApp by remember { mutableStateOf("instagram") }

    // Friend Call controls
    var callTarget by remember { mutableStateOf("") }
    var speakerDefault by remember(revision, localTick) {
        mutableStateOf(AutomationSettings.isCallSpeakerphoneDefault(context))
    }

    // Messaging controls
    var selectedMsgApp by remember { mutableStateOf("whatsapp") }
    var msgRecipient by remember { mutableStateOf("") }
    var msgBody by remember { mutableStateOf("") }

    // Alias manager
    var aliasName by remember { mutableStateOf("") }
    var aliasContact by remember { mutableStateOf("") }
    var aliasPhone by remember { mutableStateOf("") }
    var aliases by remember(localTick) { mutableStateOf(ContactsAndCommsHub.listAliases(context)) }
    var showRestrictedWizard by remember { mutableStateOf(false) }

    // Notifications preview & inline reply
    var notifList by remember { mutableStateOf<List<NotificationSnapshot>>(emptyList()) }
    var replyTargetSender by remember { mutableStateOf("") }
    var replyTargetApp by remember { mutableStateOf("") }
    var replyBody by remember { mutableStateOf("") }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    fun refreshState() {
        localTick += 1
        McpState.bumpAutomationRevision()
    }

    fun featureIcon(feature: AutomationFeature): ImageVector = when (feature) {
        AutomationFeature.SCREEN_CONTROL -> Icons.Rounded.TouchApp
        AutomationFeature.AUTO_SCROLL -> Icons.Rounded.SwipeVertical
        AutomationFeature.REELS_AUTOMATION -> Icons.Rounded.PlayArrow
        AutomationFeature.MESSENGER_AUTOMATION -> Icons.AutoMirrored.Rounded.Chat
        AutomationFeature.NOTIFICATION_REPLIES -> Icons.Rounded.NotificationsActive
        AutomationFeature.FLOATING_OVERLAY_HUD -> Icons.Rounded.Layers
        AutomationFeature.DIRECT_CALLS_SMS -> Icons.Rounded.Call
        AutomationFeature.AUTO_SKIP_ADS -> Icons.Rounded.FastForward
    }

    fun needsPermissionHint(feature: AutomationFeature): String? {
        if (!isFullBuild) return null
        return when (feature) {
            AutomationFeature.SCREEN_CONTROL,
            AutomationFeature.AUTO_SCROLL,
            AutomationFeature.REELS_AUTOMATION,
            AutomationFeature.MESSENGER_AUTOMATION,
            AutomationFeature.AUTO_SKIP_ADS ->
                if (!accessibilityConnected && !PermissionChecker.isAccessibilityEnabled(context)) "Needs Screen Control" else null
            AutomationFeature.NOTIFICATION_REPLIES -> null
            AutomationFeature.FLOATING_OVERLAY_HUD ->
                if (!Settings.canDrawOverlays(context)) "Needs Overlay Permission" else null
            AutomationFeature.DIRECT_CALLS_SMS -> null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Automation Studio", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = if (isFullBuild) {
                            "Opt-in controls · Every feature can be turned on or off individually"
                        } else {
                            "Play-Safe Edition · Zero restricted permissions, safe drafts & dialer active"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close")
                }
            }

            // Policy badge
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (isFullBuild) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                else SoftGreen.copy(alpha = 0.14f),
                border = BorderStroke(
                    1.dp,
                    if (isFullBuild) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                    else SoftGreen.copy(alpha = 0.4f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = if (isFullBuild) Icons.Rounded.AutoAwesome else Icons.Rounded.VerifiedUser,
                        contentDescription = null,
                        tint = if (isFullBuild) MaterialTheme.colorScheme.primary else SoftGreen
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isFullBuild) "Full Automation Edition (Opt-In)" else "Google Play Policy-Safe Mode",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (isFullBuild) {
                                "Simple permissions: Screen Control, Floating Overlay, Microphone & Notifications. Calling and SMS use your built-in Dialer & Messages apps safely."
                            } else {
                                "Autonomous Accessibility, Overlay, Notification Listener & Direct Call/SMS permissions are excluded to stay Play-compliant. Safe user-initiated calling, messaging, Reels launch & tools work right below."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 1) Call a Friend
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.Call, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("Call a Friend", style = MaterialTheme.typography.titleMedium)
                    }
                    OutlinedTextField(
                        value = callTarget,
                        onValueChange = { callTarget = it },
                        label = { Text("Friend name, alias (Papa/Rahul), or number") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (aliases.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(aliases) { entry ->
                                FilterChip(
                                    selected = callTarget.equals(entry.alias, ignoreCase = true),
                                    onClick = { callTarget = entry.alias },
                                    label = { Text("${entry.alias} · ${entry.contactName}") }
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = speakerDefault,
                            onClick = {
                                speakerDefault = !speakerDefault
                                AutomationSettings.setCallSpeakerphoneDefault(context, speakerDefault)
                                refreshState()
                            },
                            label = { Text("Speaker") }
                        )
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.pressBounce {
                                val target = callTarget.trim()
                                if (target.isEmpty()) {
                                    toast("Enter a name, alias, or number")
                                } else {
                                    val res = ContactsAndCommsHub.callContact(
                                        context, target, confirmed = false, speakerphone = speakerDefault
                                    )
                                    if (res.needsConfirmation && res.phoneNumber.isNotBlank()) {
                                        McpState.requestConfirmation(
                                            PendingConfirmation(
                                                title = "Call ${res.contactName}?",
                                                detail = res.phoneNumber,
                                                confirmLabel = "Call Now",
                                                isDestructive = false,
                                                toolName = "call_contact",
                                                confirmedArgs = buildJsonObject {
                                                    put("query_or_number", res.phoneNumber)
                                                    put("confirmed", true)
                                                    put("speakerphone", speakerDefault)
                                                },
                                                spokenPrompt = "Call ${res.contactName}?"
                                            )
                                        )
                                    }
                                    toast(res.detail)
                                }
                            }
                        ) {
                            Text(
                                text = if (isFullBuild && toggleStates[AutomationFeature.DIRECT_CALLS_SMS] == true) "Call / Dial" else "Open Dialer",
                                color = MaterialTheme.colorScheme.onPrimary,
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
                            )
                        }
                    }
                }
            }

            // 2) Message a Friend (WhatsApp / Messenger / Instagram / Telegram / SMS)
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Chat, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("Message a Friend", style = MaterialTheme.typography.titleMedium)
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(
                            listOf(
                                "whatsapp" to "WhatsApp",
                                "messenger" to "Messenger",
                                "instagram" to "Instagram",
                                "telegram" to "Telegram",
                                "sms" to "SMS"
                            )
                        ) { (key, label) ->
                            FilterChip(
                                selected = selectedMsgApp == key,
                                onClick = { selectedMsgApp = key },
                                label = { Text(label) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = msgRecipient,
                        onValueChange = { msgRecipient = it },
                        label = { Text("Recipient name, alias, or number") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = msgBody,
                        onValueChange = { msgBody = it },
                        label = { Text("Message text") },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.pressBounce {
                                val r = msgRecipient.trim()
                                val m = msgBody.trim()
                                if (r.isEmpty() || m.isEmpty()) {
                                    toast("Enter both recipient and message")
                                } else if (selectedMsgApp == "sms") {
                                    val sms = ContactsAndCommsHub.sendSms(context, r, m, confirmed = false)
                                    if (sms.needsConfirmation) {
                                        McpState.requestConfirmation(
                                            PendingConfirmation(
                                                title = "Send SMS to ${sms.phoneNumber}?",
                                                detail = "\"${sms.message}\"",
                                                confirmLabel = "Send SMS",
                                                isDestructive = false,
                                                toolName = "send_sms",
                                                confirmedArgs = buildJsonObject {
                                                    put("number", sms.phoneNumber)
                                                    put("message", sms.message)
                                                    put("confirmed", true)
                                                },
                                                spokenPrompt = "Send this SMS?"
                                            )
                                        )
                                    }
                                    toast(sms.detail)
                                } else {
                                    val order = ai.skydive.agent.automation.SmartTaskPilot
                                        .buildMessageOrder(selectedMsgApp, r, m)
                                    if (order != null && isFullBuild &&
                                        toggleStates[AutomationFeature.MESSENGER_AUTOMATION] == true &&
                                        SkydiveAccessibilityService.instance != null
                                    ) {
                                        toast("Opening ${order.appLabel} for ${order.recipient}…")
                                        uiScope.launch {
                                            val res = withContext(Dispatchers.IO) {
                                                ai.skydive.agent.automation.SmartTaskPilot.executeMessageOrder(context, order, autoSend = false)
                                            }
                                            toast(res.detail)
                                        }
                                    } else {
                                        val draft = ContactsAndCommsHub.openSocialMessageDraft(context, selectedMsgApp, r, m)
                                        toast(draft.detail)
                                    }
                                }
                            }
                        ) {
                            Text(
                                text = if (isFullBuild && toggleStates[AutomationFeature.MESSENGER_AUTOMATION] == true) "Compose & Confirm" else "Open Draft",
                                color = MaterialTheme.colorScheme.onPrimary,
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
                            )
                        }
                    }
                }
            }

            // 3) Reels & Auto-Scroll Pilot
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.SwipeVertical, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("Reels & Auto-Scroll", style = MaterialTheme.typography.titleMedium)
                        }
                        if (reelsRunning || autoScrollRunning) {
                            Text(
                                text = if (reelsRunning) "Reels Active" else "Scrolling",
                                color = SoftGreen,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(
                            listOf(
                                "instagram" to "Instagram",
                                "instagram lite" to "Insta Lite",
                                "tiktok" to "TikTok",
                                "youtube" to "Shorts",
                                "facebook" to "FB Reels"
                            )
                        ) { (key, label) ->
                            FilterChip(
                                selected = selectedReelApp == key,
                                onClick = { selectedReelApp = key },
                                label = { Text(label) }
                            )
                        }
                    }
                    Text("Watch to the end", style = MaterialTheme.typography.titleSmall)
                    Text("Enable Screen Control and Reels automation, then switch to Act. Pick an app above and tap Start Reels. Keep a reel open. JARVIS AI advances at the end and waits if progress is hidden. Say “stop scrolling” to end.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val pkg = when (selectedReelApp) {
                                    "instagram lite" -> "com.instagram.lite"
                                    "tiktok" -> "com.zhiliaoapp.musically"
                                    "youtube" -> "com.google.android.youtube"
                                    "facebook" -> "com.facebook.katana"
                                    else -> "com.instagram.android"
                                }
                                if (reelsRunning) {
                                    uiScope.launch {
                                        withContext(Dispatchers.IO) {
                                            SkydiveAccessibilityService.instance?.toggleReelsAutoScroll(false, selectedReelApp)
                                        }
                                        toast("Reels Pilot stopped")
                                    }
                                } else if (isFullBuild && toggleStates[AutomationFeature.REELS_AUTOMATION] == true && SkydiveAccessibilityService.instance != null) {
                                    uiScope.launch {
                                        val result = withContext(Dispatchers.IO) {
                                            SkydiveAccessibilityService.instance?.toggleReelsAutoScroll(true, selectedReelApp, autoLoop = true)
                                        }
                                        val detail = result?.get("detail")?.toString()?.trim('"').orEmpty()
                                        toast(detail.ifBlank { if (result?.get("running")?.toString() == "true") "Starting Reels Pilot" else "Could not start Reels Pilot" })
                                    }
                                } else {
                                    val launch = context.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    if (launch != null) {
                                        runCatching { context.startActivity(launch) }
                                        toast(if (isFullBuild) "Opened $selectedReelApp — turn on Screen Control & Reels toggle for auto-advance" else "Opened $selectedReelApp (Play-Safe manual view)")
                                    } else {
                                        toast("$selectedReelApp isn't installed")
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(if (reelsRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (reelsRunning) "Stop Reels" else "Start Reels")
                        }
                        if (isFullBuild) {
                            OutlinedButton(
                                onClick = {
                                    uiScope.launch {
                                        val ok = withContext(Dispatchers.IO) {
                                            SkydiveAccessibilityService.instance?.stepReel("prev")?.ok == true
                                        }
                                        if (!ok) toast("Enable Screen Control & Reels Pilot")
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp)
                            ) { Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous Reel") }
                            OutlinedButton(
                                onClick = {
                                    uiScope.launch {
                                        val ok = withContext(Dispatchers.IO) {
                                            SkydiveAccessibilityService.instance?.stepReel("next")?.ok == true
                                        }
                                        if (!ok) toast("Enable Screen Control & Reels Pilot")
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp)
                            ) { Icon(Icons.Rounded.SkipNext, contentDescription = "Next Reel") }
                        }
                    }

                    if (isFullBuild) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                        Text("Page scrolling", style = MaterialTheme.typography.titleSmall)
                        Text("Speed applies to reading pages only. Video feeds always wait for playback to end.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("down" to "Down", "up" to "Up", "left" to "Left", "right" to "Right").forEach { (dir, lbl) ->
                                FilterChip(
                                    selected = scrollDirection == dir,
                                    onClick = {
                                        scrollDirection = dir
                                        AutomationSettings.setAutoScrollDirection(context, dir)
                                    },
                                    label = { Text(lbl) }
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(1500L to "Fast 1.5s", 2600L to "Normal 2.6s", 5000L to "Slow 5s").forEach { (ms, lbl) ->
                                FilterChip(
                                    selected = scrollIntervalMs == ms,
                                    onClick = {
                                        scrollIntervalMs = ms
                                        AutomationSettings.setAutoScrollIntervalMs(context, ms)
                                    },
                                    label = { Text(lbl) }
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                val svc = SkydiveAccessibilityService.instance
                                if (autoScrollRunning) {
                                    uiScope.launch {
                                        withContext(Dispatchers.IO) { svc?.toggleAutoScroll(false) }
                                        toast("Auto-scroll stopped")
                                    }
                                } else if (svc != null && toggleStates[AutomationFeature.AUTO_SCROLL] == true) {
                                    McpState.setMode(AgentMode.ACT)
                                    uiScope.launch {
                                        withContext(Dispatchers.IO) { svc.toggleAutoScroll(true, scrollDirection, scrollIntervalMs) }
                                        toast("Auto-scroll started ($scrollDirection)")
                                    }
                                } else {
                                    toast("Enable Screen Control & Auto-Scroll toggle")
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(if (autoScrollRunning) Icons.Rounded.Stop else Icons.Rounded.SwipeVertical, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (autoScrollRunning) "Stop Auto-Scroll" else "Start Auto-Scroll ($scrollDirection)")
                        }
                    }
                }
            }

            // 4) Quick Extras (Torch, Skip Ad, Notifications & Inline Reply)
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("More Phone Automations", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                val r = SystemSettingsHub.setFlashlight(context, null)
                                toast(r.detail)
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.FlashlightOn, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Torch")
                        }
                        OutlinedButton(
                            onClick = {
                                if (!isFullBuild) {
                                    toast("Ad-skip requires Sideload Automation Edition")
                                } else {
                                    uiScope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            SkydiveAccessibilityService.instance?.trySkipVisibleAd(forceManual = true)
                                        }
                                        toast(res?.detail ?: "Turn on Screen Control to skip ads")
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.FastForward, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Skip Ad ($adsSkippedCount)")
                        }
                    }
                    if (isFullBuild) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = {
                                    if (toggleStates[AutomationFeature.FLOATING_OVERLAY_HUD] != true) {
                                        toast("Turn on Floating HUD below first")
                                    } else if (!Settings.canDrawOverlays(context)) {
                                        PermissionChecker.openOverlaySettings(context)
                                    } else {
                                        OverlayService.start(context)
                                        toast("Floating HUD opened")
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.Layers, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Show HUD")
                            }
                            OutlinedButton(
                                onClick = {
                                    if (!accessibilityConnected && !PermissionChecker.isAccessibilityEnabled(context)) {
                                        PermissionChecker.openAccessibilitySettings(context)
                                    } else {
                                        toast("Screen Control is active ✓")
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.TouchApp, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(if (accessibilityConnected) "Control ON" else "Enable Control")
                            }
                        }

                        if (notifList.isNotEmpty()) {
                            notifList.forEach { n ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                "${n.appLabel} · ${n.title}",
                                                style = MaterialTheme.typography.labelLarge,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                n.text,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (n.canDirectReply) {
                                            TextButton(onClick = {
                                                replyTargetApp = n.appLabel
                                                replyTargetSender = n.title
                                            }) { Text("Reply") }
                                        }
                                    }
                                }
                            }
                        }

                        if (replyTargetSender.isNotBlank()) {
                            OutlinedTextField(
                                value = replyBody,
                                onValueChange = { replyBody = it },
                                label = { Text("Inline reply to $replyTargetSender ($replyTargetApp)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = { replyTargetSender = ""; replyBody = "" }) { Text("Cancel") }
                                TextButton(
                                    enabled = replyBody.isNotBlank(),
                                    onClick = {
                                        val app = replyTargetApp
                                        val sender = replyTargetSender
                                        val body = replyBody
                                        uiScope.launch {
                                            val r = withContext(Dispatchers.IO) {
                                                SkydiveNotificationService.replyToNotification(app, sender, body)
                                            }
                                            toast(r.detail)
                                            if (r.ok) {
                                                replyTargetSender = ""
                                                replyBody = ""
                                            }
                                        }
                                    }
                                ) { Text("Send Reply") }
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                val intent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                runCatching { context.startActivity(intent) }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Public, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Open Device Settings")
                        }
                    }
                }
            }

            // 5) Quick Friend Aliases (works in ALL flavors with zero READ_CONTACTS!)
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Saved Friend Aliases (No Contacts Permission Needed)", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = aliasName,
                            onValueChange = { aliasName = it },
                            label = { Text("Alias (e.g. papa)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = aliasContact,
                            onValueChange = { aliasContact = it },
                            label = { Text("Name") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = aliasPhone,
                            onValueChange = { aliasPhone = it },
                            label = { Text("Phone number") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = {
                            runCatching {
                                ContactsAndCommsHub.saveAlias(context, aliasName, aliasContact, aliasPhone)
                                aliases = ContactsAndCommsHub.listAliases(context)
                                aliasName = ""
                                aliasContact = ""
                                aliasPhone = ""
                                toast("Alias saved locally")
                            }.onFailure { err -> toast(err.message ?: "Invalid alias") }
                        }) { Text("Save") }
                    }
                    aliases.forEach { entry ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${entry.alias} → ${entry.contactName} (${entry.phoneNumber})",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            IconButton(
                                onClick = {
                                    ContactsAndCommsHub.deleteAlias(context, entry.alias)
                                    aliases = ContactsAndCommsHub.listAliases(context)
                                },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Delete alias", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }

            // 6) All 8 Per-Feature Opt-In Toggles
            Text("Feature Controls (8 Optional Modules)", style = MaterialTheme.typography.titleMedium)
            AutomationFeature.entries.forEach { feature ->
                val enabled = toggleStates[feature] == true
                val hint = needsPermissionHint(feature)
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    border = BorderStroke(
                        1.dp,
                        if (enabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                        else MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = featureIcon(feature),
                            contentDescription = null,
                            tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(feature.label, style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = if (isFullBuild) feature.subtitle else feature.playSafeFallback,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (hint != null && enabled) {
                                TextButton(
                                    onClick = {
                                        val isRestrictedTarget =
                                            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                                                (feature == AutomationFeature.SCREEN_CONTROL ||
                                                    feature == AutomationFeature.AUTO_SCROLL ||
                                                    feature == AutomationFeature.REELS_AUTOMATION ||
                                                    feature == AutomationFeature.MESSENGER_AUTOMATION ||
                                                    feature == AutomationFeature.AUTO_SKIP_ADS)
                                        if (isRestrictedTarget) {
                                            showRestrictedWizard = true
                                        } else {
                                            onOpenPermissions()
                                        }
                                    },
                                    contentPadding = PaddingValues(0.dp)
                                ) {
                                    Text(hint, style = MaterialTheme.typography.labelSmall, color = WarmAmber)
                                }
                            } else if (!isFullBuild) {
                                Text(
                                    "Optional in Sideload Automation Edition (Play-Safe here)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SoftGreen
                                )
                            }
                        }
                        Switch(
                            checked = enabled,
                            enabled = isFullBuild,
                            onCheckedChange = { next ->
                                val ok = AutomationSettings.setEnabled(context, feature, next)
                                if (ok) {
                                    when (feature) {
                                        AutomationFeature.AUTO_SKIP_ADS ->
                                            SkydiveAccessibilityService.autoSkipAdsEnabled = next
                                        AutomationFeature.FLOATING_OVERLAY_HUD -> {
                                            if (!next) OverlayService.stop(context)
                                            else if (Settings.canDrawOverlays(context)) OverlayService.start(context)
                                        }
                                        AutomationFeature.AUTO_SCROLL ->
                                            if (!next) SkydiveAccessibilityService.instance?.toggleAutoScroll(false)
                                        AutomationFeature.REELS_AUTOMATION ->
                                            if (!next) SkydiveAccessibilityService.instance?.toggleReelsAutoScroll(false)
                                        else -> Unit
                                    }
                                    refreshState()
                                    toast("${feature.shortLabel}: ${if (next) "ON" else "OFF"}")
                                }
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
        }
    }

    if (showRestrictedWizard) {
        RestrictedSettingsGuideDialog(
            onOpenAppInfo = { PermissionChecker.openAppInfoSettings(context) },
            onOpenTargetSettings = { PermissionChecker.openAccessibilitySettings(context) },
            onDismiss = { showRestrictedWizard = false }
        )
    }
}
