package ai.skydive.agent.ui

import ai.skydive.agent.BuildConfig
import ai.skydive.agent.core.AgentPrefs
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

private val AI_REPORT_REASONS = listOf("Offensive", "Inaccurate", "Harmful", "Other")
private val noChatAction: (String, Boolean) -> Unit = { _, _ -> }

/** The current build keeps flags locally. Live calls have no chat row to hide. */
@Composable
fun ReportAiResponseDialog(
    onDismiss: () -> Unit,
    onReported: (reason: String, hideMessage: Boolean) -> Unit = noChatAction
) {
    val context = LocalContext.current
    var selectedReason by remember { mutableStateOf<String?>(null) }
    var hideMessage by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Flag AI response") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Why are you flagging this response? JARVIS AI saves the reason and time on this device. " +
                        "The developer won’t receive the flag or review the response.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Column(Modifier.selectableGroup()) {
                    AI_REPORT_REASONS.forEach { reason ->
                        val active = selectedReason == reason
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().selectable(
                                selected = active,
                                role = Role.RadioButton,
                                onClick = { selectedReason = reason }
                            ).padding(vertical = 14.dp)
                        ) {
                            RadioButton(selected = active, onClick = null)
                            Text(reason, modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                }
                if (onReported !== noChatAction) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().toggleable(
                            value = hideMessage,
                            role = Role.Checkbox,
                            onValueChange = { hideMessage = it }
                        ).padding(vertical = 14.dp)
                    ) {
                        Checkbox(checked = hideMessage, onCheckedChange = null)
                        Text("Hide in this chat view", modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selectedReason != null,
                onClick = {
                    selectedReason?.let { reason ->
                        AgentPrefs.recordAiContentFlag(context, reason)
                        Toast.makeText(context, "Flag saved on this device", Toast.LENGTH_SHORT).show()
                        onReported(reason, hideMessage)
                        onDismiss()
                    }
                }
            ) { Text("Save flag") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun AiPrivacyConsentDialog(
    onAccept: () -> Unit,
    onDismiss: () -> Unit
) {
    var showPolicy by remember { mutableStateOf(false) }
    if (showPolicy) {
        PrivacyPolicySummaryDialog(onDismiss = { showPolicy = false })
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Before you use AI") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("During a voice session, JARVIS AI uses your microphone. A live call can continue in the floating window until you mute or end it.")
                Text("Cloud features send relevant audio, messages, conversation context or selected images to your configured AI provider (such as Google Gemini). Optional backend speech services receive text only when configured.")
                Text("A paired assistant can receive your requests. Only share content you’re comfortable sending. AI replies can be wrong.")
                TextButton(onClick = { showPolicy = true }) { Text("Read the privacy policy") }
            }
        },
        confirmButton = { TextButton(onClick = onAccept) { Text("Agree and continue") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } }
    )
}

@Composable
private fun PolicySection(heading: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(heading, style = MaterialTheme.typography.titleSmall)
        Text(body, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun PrivacyPolicySummaryDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val flagCount = remember { AgentPrefs.getAiContentFlagCount(context) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("JARVIS AI privacy policy") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text("Applies to JARVIS AI ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelMedium)
                PolicySection(
                    "Voice and chat",
                    "JARVIS AI uses your messages and microphone audio to understand requests and speak replies. Live calls can continue when you switch apps. Mute or end a call to stop microphone input. You can revoke microphone and notification access in Android Settings."
                )
                PolicySection(
                    "Cloud providers and local models",
                    "The features you use determine which providers receive data. Google Gemini can process audio, text and selected images. Optional backend speech providers receive reply text and voice settings only when configured. Each provider applies its own retention and deletion rules. Local model inference runs on this device. Speech, search, model downloads and connected tools can still use the network."
                )
                PolicySection(
                    "Shared content and phone actions",
                    "The Android share sheet and pickers let you choose text, links, photos or a contact. A photo used for cloud image generation is sent to the image provider. Opening a link, draft or dialer passes the relevant information to the app that handles it."
                )
                if (BuildConfig.ENABLE_SCREEN_CONTROL) {
                    PolicySection(
                        "Screen control & overlay",
                        "If enabled, screen control can read interface text and perform gestures when you ask, and floating overlay keeps your companion visible across apps. Password and PIN fields are masked. Disable these permissions anytime in Android Settings."
                    )
                }
                PolicySection(
                    "Paired assistants",
                    "The local MCP bridge lets a paired client read queued requests and use available tools. Treat pairing instructions and configuration as private because they can include an access token. Stop the bridge or rotate its token to disconnect a client."
                )
                PolicySection(
                    "What stays on your phone",
                    "JARVIS AI stores preferences, conversation history and saved memories to personalize replies. It protects saved API keys and the pairing token with Android Keystore. If secure storage is unavailable, new credentials may work only for the current session. App backups are disabled."
                )
                PolicySection(
                    "AI flags and safety",
                    "Check important answers before acting. You have saved $flagCount flags on this device. JARVIS AI keeps a count and the most recent reason and time. Flags stay on this phone. Hiding a reply changes the current chat view only."
                )
                PolicySection(
                    "Removing your data",
                    "Clear JARVIS AI’s storage in Android Settings or uninstall it to remove local app data, including saved settings, memories and flags. Delete exported files separately. For information already shared, use the receiving provider’s or paired client’s privacy controls."
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
