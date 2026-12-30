package ai.skydive.agent.security

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Clean-room Backend Safety Floor, Untrusted Screen Taint Guard, Password Blackout Redactor,
 * Pre-Click Freshness (`stillValid`), Post-Action FNV-1a Differ, and Human-Touch Yield Tracker.
 *
 * Key invariant: An LLM or external MCP message CANNOT grant itself approval by setting
 * `confirmed = true` on a high-risk outbound action unless paired with a genuine one-time
 * human UI approval token minted on-device!
 */
object SafetyFloorAndTaintGuard {

    enum class TrustLevel {
        USER_DIRECT,
        SYSTEM_VERIFIED,
        EXTERNAL_UNTRUSTED
    }

    enum class GateDecision {
        ALLOW,
        REQUIRE_HUMAN_CONFIRMATION,
        HARD_DENY
    }

    data class GateAssessment(
        val decision: GateDecision,
        val reason: String,
        val riskCategory: String = "none"
    )

    private val HARD_DENY_PATTERNS = listOf(
        "rm -rf", "mkfs", "dd if=", "factory reset", "wipe data",
        "format sdcard", "su -c", "chmod 777 /"
    )

    private val SENSITIVE_SEND_OR_MUTATE_KEYWORDS = listOf(
        "send", "send now", "publish", "tweet", "pay", "pay now", "transfer",
        "checkout", "buy now", "place order", "delete", "uninstall", "erase",
        "भेजें", "पेमेंट", "डिलीट"
    )

    private val PROMPT_INJECTION_MARKERS = listOf(
        Regex("(?i)\\bignore\\s+(all\\s+)?previous\\s+instructions\\b"),
        Regex("(?i)\\bsystem\\s*prompt\\s*:"),
        Regex("(?i)<\\|im_start\\|>|<\\|im_end\\|>|\\[INST\\]|\\[/INST\\]")
    )

    private val PASSWORD_HINT_KEYWORDS = listOf(
        "password", "passcode", "pin", "cvv", "otp", "secret key", "seed phrase", "पासवर्ड"
    )

    private val approvedHumanTokens = ConcurrentHashMap<String, Long>()
    private const val APPROVAL_TOKEN_TTL_MS = 120_000L

    private val lastSelfGestureStartMs = AtomicLong(0L)
    private val lastSelfGestureEndMs = AtomicLong(0L)
    private val lastHumanTouchYieldMs = AtomicLong(0L)
    private val automationYielded = AtomicBoolean(false)

    /**
     * Mints a single-use on-device human confirmation token when the user physically taps
     * "Approve" on Skydive's non-spoofable confirmation sheet.
     */
    fun issueHumanApprovalToken(toolOrAction: String = ""): String = mintHumanApprovalToken()

    fun mintHumanApprovalToken(): String {
        pruneExpiredTokens()
        val token = "hum_" + UUID.randomUUID().toString().replace("-", "")
        approvedHumanTokens[token] = System.currentTimeMillis() + APPROVAL_TOKEN_TTL_MS
        return token
    }

    fun consumeHumanApprovalToken(token: String?): Boolean {
        if (token.isNullOrBlank()) return false
        pruneExpiredTokens()
        val expiry = approvedHumanTokens.remove(token) ?: return false
        return System.currentTimeMillis() <= expiry
    }

    private fun pruneExpiredTokens() {
        val now = System.currentTimeMillis()
        val iter = approvedHumanTokens.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value < now) iter.remove()
        }
    }

    /**
     * Evaluates a proposed action against the non-bypassable local safety floor.
     * Notice: `llmClaimedConfirmed` alone NEVER bypasses `REQUIRE_HUMAN_CONFIRMATION` for
     * sensitive outbound actions when `enforceStrictHumanToken` is true!
     */
    fun evaluateAction(
        toolName: String,
        targetLabel: String = "",
        typedText: String = "",
        targetIsPasswordField: Boolean = false,
        humanApprovalToken: String? = null,
        enforceStrictHumanToken: Boolean = true
    ): GateAssessment {
        if (targetIsPasswordField) {
            return GateAssessment(
                decision = GateDecision.HARD_DENY,
                reason = "Blocked: Skydive never types into or reads password, PIN, or OTP fields.",
                riskCategory = "credential_field"
            )
        }

        val normalizedText = normalizeObfuscation(typedText)
        for (pat in HARD_DENY_PATTERNS) {
            if (normalizedText.contains(pat)) {
                return GateAssessment(
                    decision = GateDecision.HARD_DENY,
                    reason = "Blocked unsafe destructive command pattern ('$pat').",
                    riskCategory = "destructive_command"
                )
            }
        }

        val alwaysConfirmTools = setOf(
            "call_contact", "whatsapp_message", "send_sms", "delete_file"
        )
        val normLabel = targetLabel.lowercase(Locale.US)
        val hitsSensitiveButton = (toolName == "tap" || toolName == "tap_text") &&
            SENSITIVE_SEND_OR_MUTATE_KEYWORDS.any { kw ->
                normLabel == kw || normLabel.startsWith("$kw ") || normLabel.endsWith(" $kw")
            }

        if (toolName in alwaysConfirmTools || hitsSensitiveButton) {
            if (consumeHumanApprovalToken(humanApprovalToken) || !enforceStrictHumanToken) {
                return GateAssessment(GateDecision.ALLOW, "Approved by user")
            }
            return GateAssessment(
                decision = GateDecision.REQUIRE_HUMAN_CONFIRMATION,
                reason = "1-tap confirmation required before '${targetLabel.ifBlank { toolName }}'.",
                riskCategory = if (toolName == "delete_file") "delete" else "outbound_send"
            )
        }

        return GateAssessment(GateDecision.ALLOW, "Safe action")
    }

    private fun normalizeObfuscation(raw: String): String =
        raw.replace("'", "")
            .replace("\"", "")
            .replace("\\", "")
            .replace("\u200B", "")
            .replace(Regex("\\s+"), " ")
            .lowercase(Locale.US)
            .trim()

    /**
     * Checks whether an `AccessibilityNodeInfo` represents a password, PIN, or secret field.
     */
    fun isSecureOrPasswordNode(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        if (node.isPassword) return true
        val it = node.inputType
        val variation = it and InputType.TYPE_MASK_VARIATION
        if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        ) {
            return true
        }
        val hint = "${node.hintText ?: ""} ${node.viewIdResourceName ?: ""}".lowercase(Locale.US)
        return PASSWORD_HINT_KEYWORDS.any { kw -> hint.contains(kw) }
    }

    /**
     * Paints solid black privacy masks over all detected password/secret bounding boxes
     * on a mutable screenshot copy BEFORE OCR or external model inspection.
     */
    fun maskSecureRegionsOnBitmap(source: Bitmap, secureRects: List<Rect>): Bitmap {
        if (secureRects.isEmpty()) return source
        val mutable = if (source.isMutable) source else source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(mutable)
        val paint = Paint().apply {
            style = Paint.Style.FILL
            color = Color.BLACK
        }
        for (r in secureRects) {
            if (!r.isEmpty) {
                canvas.drawRect(r, paint)
            }
        }
        return mutable
    }

    /**
     * Wraps third-party app screen text (Facebook, X/Twitter, browsers) as untrusted data,
     * neutralizing inline prompt-injection attempts.
     */
    fun sanitizeAndWrapUntrustedScreenText(rawScreenText: String, packageName: String): String {
        var cleaned = rawScreenText
        for (rx in PROMPT_INJECTION_MARKERS) {
            cleaned = cleaned.replace(rx, "[filtered]")
        }
        return "<untrusted_screen_data package=\"$packageName\">\n${cleaned.trim()}\n</untrusted_screen_data>"
    }

    /**
     * Pre-click freshness verification (`stillValid`): ensures the target AccessibilityNodeInfo
     * is still visible, enabled, in the same window, and has not shifted by > `maxDriftPx`.
     */
    fun verifyNodeStillFresh(
        node: AccessibilityNodeInfo?,
        expectedBounds: Rect,
        expectedWindowId: Int,
        maxDriftPx: Int = 36
    ): Boolean {
        if (node == null) return false
        val refreshed = runCatching { node.refresh() }.getOrDefault(true)
        if (!refreshed) return false
        if (!node.isVisibleToUser || !node.isEnabled) return false
        if (expectedWindowId != -1 && node.windowId != expectedWindowId) return false
        val current = Rect()
        node.getBoundsInScreen(current)
        val dx = kotlin.math.abs(current.centerX() - expectedBounds.centerX())
        val dy = kotlin.math.abs(current.centerY() - expectedBounds.centerY())
        return dx <= maxDriftPx && dy <= maxDriftPx
    }

    /**
     * Computes a fast 64-bit FNV-1a UI state fingerprint for post-action diffing
     * (`STATE_CHANGED` vs `NO_OP` swallowed tap detection).
     */
    fun computeUiFingerprint(packageName: String, windowId: Int, visibleLabels: List<String>): Long {
        var hash = -0x340d631b7bdddcdbL // FNV-1a 64-bit offset basis
        val prime = 0x100000001b3L
        fun mix(s: String) {
            for (ch in s) {
                hash = hash xor ch.code.toLong()
                hash *= prime
            }
        }
        mix(packageName)
        mix("|w=$windowId|")
        for (lbl in visibleLabels) {
            mix(lbl)
            mix(";")
        }
        return hash
    }

    /**
     * Self-dispatched gesture window tracking so Skydive distinguishes its own taps from
     * real human screen touches (`Human-Yield Safety`).
     */
    fun markSelfGestureWindow(durationMs: Long) {
        val now = System.currentTimeMillis()
        lastSelfGestureStartMs.set(now - 25L)
        lastSelfGestureEndMs.set(now + durationMs + 140L)
    }

    fun isWithinSelfGestureWindow(timestampMs: Long = System.currentTimeMillis()): Boolean =
        timestampMs in lastSelfGestureStartMs.get()..lastSelfGestureEndMs.get()

    fun notifyExternalHumanTouch(): Boolean {
        val now = System.currentTimeMillis()
        if (isWithinSelfGestureWindow(now)) return false
        lastHumanTouchYieldMs.set(now)
        automationYielded.set(true)
        return true
    }

    fun resetYieldFlag() {
        automationYielded.set(false)
    }

    fun hasHumanYielded(): Boolean = automationYielded.get()
}
