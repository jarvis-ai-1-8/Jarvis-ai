package ai.skydive.agent.automation

import android.content.Context
import ai.skydive.agent.accessibility.UiNodeSnapshot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.hypot

data class UiActionTrace(
    val timestampMs: Long,
    val appPkg: String,
    val toolName: String,
    val userGoal: String,
    val nodeId: String,
    val resolvedLabel: String,
    val shortResId: String,
    val xNorm: Float,
    val yNorm: Float,
    val preDigestHash: String,
    val preClickSeq: Long
)

data class MistakeRule(
    val appPackage: String,
    val userGoal: String,
    val forbiddenResId: String = "",
    val forbiddenLabel: String = "",
    val forbiddenXNorm: Float? = null,
    val forbiddenYNorm: Float? = null,
    val preferredTarget: String = "",
    val ruleSummary: String = "",
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Closed-loop "Never-Repeat-Mistakes" self-learning engine:
 * - Action trace ring buffer (16 recent UI actions) + 12s -250 dead-wrapper penalty on silent no-ops
 * - Bilingual Hindi/Hinglish/English automatic correction & direct veto learner
 * - Hard deterministic enforcement (-600 veto, +160 boost, goal/label redirection)
 * - Deduplicated persistent storage (max 64 rules) in SharedPreferences("skydive_mistake_rules_v1")
 */
object MistakeRuleEngine {

    const val PREFS_NAME = "skydive_mistake_rules_v1"
    const val KEY_RULES_JSON = "rules_json"
    const val MAX_RULES = 64
    const val MAX_TRACE = 16
    const val DIRECT_VETO_WINDOW_MS = 95_000L
    const val DEAD_NODE_PENALTY_TTL_MS = 12_000L
    const val HARD_VETO_SCORE = -600
    const val PREFERRED_BOOST_SCORE = 160
    const val FORBIDDEN_COORD_RADIUS = 0.048f

    interface RuleStorage {
        fun read(): String?
        fun write(value: String)
    }

    private class PrefsStorage(context: Context) : RuleStorage {
        private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        override fun read(): String? = prefs.getString(KEY_RULES_JSON, null)
        override fun write(value: String) {
            prefs.edit().putString(KEY_RULES_JSON, value).apply()
        }
    }

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var storage: RuleStorage? = null
    private val rules = ArrayList<MistakeRule>(MAX_RULES)
    private val actionTrace = ArrayDeque<UiActionTrace>(MAX_TRACE)

    private val META_WORDS = setOf(
        "गलती", "दोबारा", "मत", "करना", "करो", "यह", "ये", "ऐसे", "बटन", "क्लिक", "टैप", "नहीं", "गलत",
        "mistake", "repeat", "again", "dobara", "mat", "karo", "karna", "isko", "aise", "this", "that",
        "button", "tab", "click", "tap", "wrong", "dont", "don't", "never", "no", "not", "please", "bhai", "yaar"
    )

    private val CONTRAST_EN_RE = Regex(
        """(?i)(?:not|don'?t\s+(?:click|tap|open|press|use)|never\s+(?:click|tap|open|press)|instead\s+of)\s+""" +
            """([a-zA-Z0-9_\u0900-\u097F ]{2,36}?)(?:\s*[,،]\s*|\s+(?:instead|rather|click|tap|open|press|use|select|karo|kholo|dabao)\s+)""" +
            """([a-zA-Z0-9_\u0900-\u097F ]{2,36})"""
    )
    private val CONTRAST_HI_RE = Regex(
        """(?i)(?:नहीं\s*[,،]?\s*|no\s*[,،]?\s*|अरे\s+|ऐसे\s+नहीं\s*[,،]?\s*)?([a-zA-Z0-9_\u0900-\u097F ]{2,36}?)\s+""" +
            """(?:पे\s+|पर\s+|को\s+|बटन\s+|आइकन\s+|टैब\s+)?(?:नहीं|मत|ना|nahi|nahin|mat)\s*[,،]?\s*""" +
            """(?:बल्कि\s+|सिर्फ\s+|बजाए\s+|इसको\s+|तो\s+)?([a-zA-Z0-9_\u0900-\u097F ]{2,36}?)\s*""" +
            """(?:पे|पर|को|बटन|खोलो|दबाओ|चलाओ|करो|ओपन|क्लिक|टैप|open|click|tap|press|karo|kholo|dabao|[,،]|$)"""
    )
    private val AISE_NAHI_RE = Regex(
        """(?i)(?:ऐसे\s+नहीं|aise\s+nahi|aise\s+nahin)\s*[,،]?\s*([a-zA-Z0-9_\u0900-\u097F ]{2,36}?)\s*(?:पर|पे|को|खोलो|क्लिक|टैप|दबाओ|open|click|tap|press|karo|kholo|$)"""
    )
    private val CORRECTION_CUES = listOf(
        "गलती", "गलत", "दोबारा मत", "मत करो", "मत करना", "ऐसे नहीं", "नहीं ", " नहीं",
        "mistake", "wrong button", "wrong tab", "galat", "dobara mat", "aise nahi",
        "don't click", "never click", "don't repeat", "never repeat", "instead of"
    )
    private val VETO_ONLY_CUES = listOf(
        "गलती मत", "गलती दोबारा", "ये mistake", "यह mistake", "mistake दोबारा",
        "don't repeat this mistake", "never repeat this mistake", "wrong button", "wrong tab", "wrong click", "wrong option", "wrong target", "wrong icon", "clicked the wrong",
        "गलत बटन", "गलत टैब", "galat click", "galat button",
        "wrong chat", "wrong community", "wrong conversation", "wrong person", "गलत चैट",
        "गलत कम्युनिटी", "गलत जगह", "गलत व्यक्ति", "galat chat", "galat jagah",
        "never make this mistake", "never make that mistake", "don't do that again", "never do that again",
        "dobara mat karna", "dubara mat karna", "दोबारा मत करना", "फिर से मत करना"
    )

    fun init(context: Context) {
        initWithStorage(PrefsStorage(context))
    }

    internal fun initWithStorage(customStorage: RuleStorage) {
        synchronized(lock) {
            storage = customStorage
            loadLocked()
        }
        installHooks()
    }

    fun installHooks() {
        SemanticNodeScorer.externalScorerAdjuster = { appPkg, query, node ->
            scoreAdjustment(appPkg, query, node)
        }
        SemanticNodeScorer.externalRedirector = { appPkg, query ->
            redirectQuery(appPkg, query)
        }
    }

    fun clearForTest(customStorage: RuleStorage? = null) {
        synchronized(lock) {
            rules.clear()
            actionTrace.clear()
            storage = customStorage
            if (customStorage != null) {
                loadLocked()
            }
        }
        installHooks()
    }

    fun getRulesSnapshot(): List<MistakeRule> = synchronized(lock) { rules.toList() }

    fun recordUiAction(
        appPkg: String,
        toolName: String,
        userGoal: String,
        nodeId: String,
        resolvedLabel: String,
        shortResId: String,
        xNorm: Float,
        yNorm: Float,
        preDigestHash: String,
        preClickSeq: Long,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val trace = UiActionTrace(
            timestampMs = nowMs,
            appPkg = appPkg.trim().lowercase(Locale.US).ifBlank { "*" },
            toolName = toolName,
            userGoal = userGoal.trim().lowercase(Locale.US),
            nodeId = nodeId,
            resolvedLabel = resolvedLabel.trim(),
            shortResId = shortResId.substringAfterLast('/', shortResId).trim().lowercase(Locale.US),
            xNorm = xNorm.coerceIn(0f, 1f),
            yNorm = yNorm.coerceIn(0f, 1f),
            preDigestHash = preDigestHash,
            preClickSeq = preClickSeq
        )
        synchronized(lock) {
            actionTrace.addLast(trace)
            while (actionTrace.size > MAX_TRACE) actionTrace.removeFirst()
        }
    }

    fun penalizeIfNoOp(
        appPkg: String,
        node: UiNodeSnapshot,
        preDigestHash: String,
        postDigestHash: String,
        preClickSeq: Long,
        postClickSeq: Long,
        penalties: MutableMap<String, Long>,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val digestUnchanged = preDigestHash.isNotEmpty() && preDigestHash == postDigestHash
        val clickUnchanged = preClickSeq == postClickSeq
        if (digestUnchanged && clickUnchanged) {
            penalties[SemanticNodeScorer.deadNodeKey(appPkg, node)] = nowMs + DEAD_NODE_PENALTY_TTL_MS
            return true
        }
        return false
    }

    fun lastAction(nowMs: Long = System.currentTimeMillis()): UiActionTrace? = synchronized(lock) {
        actionTrace.peekLast()?.takeIf { nowMs - it.timestampMs in 0L..DIRECT_VETO_WINDOW_MS }
    }

    fun saveRule(
        appPackage: String,
        userGoal: String,
        wrongTarget: String,
        correctTarget: String = "",
        ruleSummary: String = "",
        forbiddenResId: String = "",
        forbiddenXNorm: Float? = null,
        forbiddenYNorm: Float? = null,
        nowMs: Long = System.currentTimeMillis()
    ): MistakeRule {
        val pkg = appPackage.trim().lowercase(Locale.US)
        require(pkg.isNotBlank() && pkg != "*") { "Open the app where this correction applies." }
        val goal = userGoal.substringBefore('\n').trim().lowercase(Locale.US).take(96).ifBlank { "*" }
        val cleanWrong = cleanTargetToken(wrongTarget)
        val cleanRight = cleanTargetToken(correctTarget)
        val cleanRes = forbiddenResId.trim().substringAfterLast('/', forbiddenResId.trim()).lowercase(Locale.US)
            .ifBlank { if (cleanWrong.startsWith("#")) cleanWrong.removePrefix("#") else "" }
        val cleanWrongLabel = cleanWrong.removePrefix("#")
        require(cleanRes.isNotBlank() || cleanWrongLabel.isNotBlank()) { "Identify the incorrect control first." }
        val summary = ruleSummary.substringBefore('\n').trim().take(180).ifBlank {
            "[$pkg] Goal '$goal': NEVER click '${cleanRes.ifBlank { cleanWrongLabel }}'" +
                if (cleanRight.isNotBlank()) "; ALWAYS use '$cleanRight'" else ""
        }
        val entry = MistakeRule(
            appPackage = pkg,
            userGoal = goal,
            forbiddenResId = cleanRes,
            forbiddenLabel = cleanWrongLabel,
            forbiddenXNorm = forbiddenXNorm,
            forbiddenYNorm = forbiddenYNorm,
            preferredTarget = cleanRight.removePrefix("#"),
            ruleSummary = summary,
            updatedAtMs = nowMs
        )
        synchronized(lock) {
            rules.removeAll { existing ->
                existing.appPackage == entry.appPackage &&
                    existing.userGoal == entry.userGoal &&
                    existing.forbiddenResId == entry.forbiddenResId &&
                    existing.forbiddenLabel == entry.forbiddenLabel
            }
            rules.add(0, entry)
            while (rules.size > MAX_RULES) rules.removeAt(rules.lastIndex)
            persistLocked()
        }
        return entry
    }

    /**
     * Parses Hindi, Hinglish, and English contrastive corrections or direct mistake vetoes
     * and persists a deterministic rule immediately.
     */
    fun detectAndLearnCorrection(
        utterance: String,
        activeAppPkg: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): MistakeRule? {
        val raw = utterance.trim()
        if (raw.length < 4) return null
        val low = raw.lowercase(Locale.US).replace("’", "'")
        if (Regex("""^(?:please )?(?:type|write|send|reply|text|say|message|search|explain|translate)\b""").containsMatchIn(low)) return null
        val directVeto = VETO_ONLY_CUES.any { low.contains(it) }
        if (!directVeto && CORRECTION_CUES.none { low.contains(it) } && !low.startsWith("not ")) return null
        val recent = lastAction(nowMs)
        val pkg = activeAppPkg.trim().lowercase(Locale.US).ifBlank { recent?.appPkg.orEmpty() }
        if (pkg.isBlank() || pkg == "*") return null
        val last = recent?.takeIf { it.appPkg == pkg }
        if (last == null && !low.startsWith("not ") && !low.startsWith("instead of ") &&
            !low.startsWith("नहीं,") && !low.startsWith("no,")) return null
        if (low.startsWith("message ") || low.startsWith("send ") || low.startsWith("text ")) return null

        val correction = Regex("""(?i)^(?:wrong (?:button|tab|click|option|target|icon)|you clicked the wrong (?:button|option))[,!. ]+(?:i meant |(?:click|tap|use) (?:the )?)(.{2,48})$""").matchEntire(raw)
        if (correction != null && last != null) {
            val right = cleanTargetToken(correction.groupValues[1])
            val wrong = last.resolvedLabel.substringBefore('\n').ifBlank { last.shortResId }
            if (isMeaningfulTarget(right) && cleanTargetToken(wrong).isNotBlank() && right != cleanTargetToken(wrong))
                return saveRule(pkg, last.userGoal, wrong, right, forbiddenResId = last.shortResId,
                    forbiddenXNorm = last.xNorm, forbiddenYNorm = last.yNorm, nowMs = nowMs)
        }
        val contrastMatch = CONTRAST_EN_RE.find(raw) ?: CONTRAST_HI_RE.find(raw)
        if (contrastMatch != null) {
            val w = cleanTargetToken(contrastMatch.groupValues[1])
            val r = cleanTargetToken(contrastMatch.groupValues[2])
            if (isMeaningfulTarget(w) && isMeaningfulTarget(r) && w != r) {
                val goal = last?.userGoal?.takeIf { it.isNotBlank() } ?: r
                val fRes = if (last != null && (last.shortResId == w || last.resolvedLabel.equals(w, true))) last.shortResId else ""
                val fx = if (fRes.isNotEmpty() || (last != null && last.resolvedLabel.equals(w, true))) last?.xNorm else null
                val fy = if (fx != null) last?.yNorm else null
                return saveRule(
                    appPackage = pkg,
                    userGoal = goal,
                    wrongTarget = w,
                    correctTarget = r,
                    forbiddenResId = fRes,
                    forbiddenXNorm = fx,
                    forbiddenYNorm = fy,
                    nowMs = nowMs
                )
            }
        }

        val aiseNahiMatch = AISE_NAHI_RE.find(raw)
        if (aiseNahiMatch != null && last != null) {
            val r = cleanTargetToken(aiseNahiMatch.groupValues[1])
            val prior = last.resolvedLabel.substringBefore('\n').ifBlank { last.shortResId }
            if (isMeaningfulTarget(r) && (cleanTargetToken(prior).isNotBlank() || last.shortResId.isNotBlank())) {
                return saveRule(
                    appPackage = pkg,
                    userGoal = last.userGoal.ifBlank { r },
                    wrongTarget = prior,
                    correctTarget = r,
                    forbiddenResId = last.shortResId,
                    forbiddenXNorm = last.xNorm,
                    forbiddenYNorm = last.yNorm,
                    nowMs = nowMs
                )
            }
        }

        if (last != null && directVeto) {
            val wrong = last.resolvedLabel.substringBefore('\n').ifBlank { last.shortResId }
            if (cleanTargetToken(wrong).isNotBlank() || last.shortResId.isNotBlank()) {
                return saveRule(
                    appPackage = pkg,
                    userGoal = last.userGoal.ifBlank { "*" },
                    wrongTarget = wrong,
                    correctTarget = "",
                    forbiddenResId = last.shortResId,
                    forbiddenXNorm = last.xNorm,
                    forbiddenYNorm = last.yNorm,
                    nowMs = nowMs
                )
            }
        }
        return null
    }

    fun redirectQuery(appPackage: String, rawQuery: String): String? {
        val pkg = appPackage.trim().lowercase(Locale.US)
        val q = rawQuery.trim().lowercase(Locale.US).removePrefix("#")
        if (q.isEmpty()) return null
        val snapshot = synchronized(lock) { rules.toList() }
        for (rule in snapshot) {
            if (!ruleAppliesToApp(rule, pkg)) continue
            if (rule.preferredTarget.isBlank()) continue
            val matchesGoal = rule.userGoal != "*" && q == rule.userGoal
            // A correction can veto a control, but cannot authorize a different requested action.
            if (matchesGoal && !ScreenCommands.isSend(rule.preferredTarget)) {
                return rule.preferredTarget
            }
        }
        return null
    }

    fun scoreAdjustment(appPackage: String, query: String, node: UiNodeSnapshot): Int {
        val pkg = appPackage.trim().lowercase(Locale.US)
        val qLow = query.trim().lowercase(Locale.US).removePrefix("#")
        val shortRes = node.viewIdResourceName.substringAfterLast('/', node.viewIdResourceName).trim().lowercase(Locale.US)
        val lblLow = node.label.trim().lowercase(Locale.US)
        val snapshot = synchronized(lock) { rules.toList() }

        var boosted = false
        val chatApp = ScreenCommands.isMessagingPackage(pkg)
        for (rule in snapshot) {
            if (!ruleAppliesToApp(rule, pkg)) continue
            // Chat lists reuse one ID and position for many people. Never blacklist an entire list.
            val lblForbidden = rule.forbiddenLabel.isNotBlank() &&
                (lblLow == rule.forbiddenLabel || lblLow.substringBefore('\n') == rule.forbiddenLabel)
            val resForbidden = rule.forbiddenResId.isNotBlank() && shortRes == rule.forbiddenResId &&
                (lblLow.isBlank() || rule.forbiddenLabel.isBlank() || rule.forbiddenLabel == rule.forbiddenResId || lblForbidden)
            val preferred = rule.preferredTarget
            val nodeIsPreferred = preferred.isNotBlank() && (shortRes == preferred || lblLow == preferred)
            val coordForbidden = !chatApp && !nodeIsPreferred && rule.forbiddenXNorm != null && rule.forbiddenYNorm != null &&
                (qLow == rule.userGoal || qLow == rule.forbiddenLabel || qLow == rule.forbiddenResId) &&
                hypot((node.normCenterX - rule.forbiddenXNorm).toDouble(), (node.normCenterY - rule.forbiddenYNorm).toDouble()) <= FORBIDDEN_COORD_RADIUS
            if (resForbidden || lblForbidden || coordForbidden) return HARD_VETO_SCORE
            if (nodeIsPreferred && (qLow == rule.userGoal || qLow == rule.forbiddenLabel ||
                    qLow == rule.forbiddenResId || qLow == preferred)) boosted = true
        }
        return if (boosted) PREFERRED_BOOST_SCORE else 0
    }

    fun formatActiveRulesForPrompt(appPackage: String): String {
        val pkg = appPackage.trim().lowercase(Locale.US)
        val matching = synchronized(lock) {
            rules.filter { ruleAppliesToApp(it, pkg) }.take(10)
        }
        if (matching.isEmpty()) return ""
        return buildString {
            appendLine("LEARNED_MISTAKE_RULES (ALWAYS ENFORCE — NEVER REPEAT):")
            for (r in matching) {
                append("- ").append(r.ruleSummary).append('\n')
            }
        }.trim()
    }

    private fun ruleAppliesToApp(rule: MistakeRule, appPkgLow: String): Boolean =
        appPkgLow.isNotBlank() && appPkgLow != "*" && rule.appPackage == appPkgLow

    private fun cleanTargetToken(raw: String): String {
        val tokens = raw.trim().lowercase(Locale.US)
            .replace(Regex("""[,.?!।"'`]+"""), " ")
            .split(Regex("""\s+"""))
            .filter { it.isNotBlank() && it !in META_WORDS }
        return tokens.joinToString(" ").trim().take(48)
    }

    private fun isMeaningfulTarget(clean: String): Boolean =
        clean.length >= 2 && clean.split(' ').none { it in META_WORDS }

    private fun loadLocked() {
        rules.clear()
        val raw = storage?.read().orEmpty()
        if (raw.isBlank()) return
        runCatching {
            val arr = json.parseToJsonElement(raw).jsonArray
            for (el in arr) {
                runCatching {
                    val obj = el.jsonObject
                    rules.add(
                        MistakeRule(
                            appPackage = obj["app_package"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "*" },
                            userGoal = obj["user_goal"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "*" },
                            forbiddenResId = obj["forbidden_res_id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            forbiddenLabel = obj["forbidden_label"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            forbiddenXNorm = obj["forbidden_x_norm"]?.jsonPrimitive?.doubleOrNull?.toFloat(),
                            forbiddenYNorm = obj["forbidden_y_norm"]?.jsonPrimitive?.doubleOrNull?.toFloat(),
                            preferredTarget = obj["preferred_target"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            ruleSummary = obj["rule_summary"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            updatedAtMs = obj["updated_at_ms"]?.jsonPrimitive?.longOrNull ?: 0L
                        )
                    )
                }
            }
        }
    }

    private fun persistLocked() {
        val arr: JsonArray = buildJsonArray {
            for (r in rules) {
                add(
                    buildJsonObject {
                        put("app_package", r.appPackage)
                        put("user_goal", r.userGoal)
                        put("forbidden_res_id", r.forbiddenResId)
                        put("forbidden_label", r.forbiddenLabel)
                        r.forbiddenXNorm?.let { put("forbidden_x_norm", it.toDouble()) }
                        r.forbiddenYNorm?.let { put("forbidden_y_norm", it.toDouble()) }
                        put("preferred_target", r.preferredTarget)
                        put("rule_summary", r.ruleSummary)
                        put("updated_at_ms", r.updatedAtMs)
                    }
                )
            }
        }
        storage?.write(arr.toString())
    }
}
