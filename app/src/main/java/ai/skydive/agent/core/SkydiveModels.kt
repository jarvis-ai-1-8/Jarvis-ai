package ai.skydive.agent.core

import kotlinx.serialization.json.JsonObject
import java.util.UUID

/**
 * Preferred speech/recognition language selection exposed in Settings.
 */
enum class VoiceLanguagePref(val label: String, val sttTag: String, val wireValue: String) {
    AUTO("Auto (Hi + En)", "en-IN", "auto"),
    EN_IN("English", "en-IN", "en-IN"),
    HI_IN("Hindi", "hi-IN", "hi-IN");

    companion object {
        fun fromWire(raw: String?): VoiceLanguagePref = when (raw?.trim()?.lowercase()) {
            "en-in", "en" -> EN_IN
            "hi-in", "hi" -> HI_IN
            else -> AUTO
        }
    }
}

/**
 * Represents a sensitive action (placing a phone call, sending WhatsApp/SMS, deleting a file,
 * publishing/uploading) waiting for explicit 1-tap user confirmation inside the calm bottom sheet.
 */
data class PendingConfirmation(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val detail: String,
    val confirmLabel: String = "Confirm",
    val isDestructive: Boolean = false,
    val toolName: String,
    val confirmedArgs: JsonObject,
    val spokenPrompt: String = title
)
