package ai.skydive.agent.overlay

import ai.skydive.agent.brain.RichExplanationCard
import ai.skydive.agent.brain.RichMediaImage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/**
 * Palette tones for the Iron-Man holographic glass HUD.
 * Strictly geometric/technical accents (MIT open-skydive / ITACHI non-Sharingan palette).
 */
enum class HoloTone(val coreHex: String, val glowHex: String, val softBgHex: String) {
    CYAN("#38BDF8", "#5538BDF8", "#240C2540"),
    ICE("#E0F2FE", "#44BAE6FD", "#200E1E33"),
    AMBER("#FBBF24", "#55FBBF24", "#263B2505"),
    EMERALD("#34D399", "#5534D399", "#24063322"),
    CORAL("#FB7185", "#55FB7185", "#26380A18"),
    VIOLET("#A78BFA", "#55A78BFA", "#261E1140");

    companion object {
        fun fromName(raw: String?): HoloTone = when (raw?.trim()?.lowercase(Locale.US)) {
            "amber", "gold", "yellow", "warn" -> AMBER
            "emerald", "green", "teal", "ok", "accent" -> EMERALD
            "coral", "red", "pink", "danger" -> CORAL
            "violet", "purple", "lilac" -> VIOLET
            "ice", "white" -> ICE
            else -> CYAN
        }
    }
}

/**
 * Single declarative visual mark in normalized 0..1000 coordinates.
 * Never executes model code or HTML — rendered purely on Skydive's native GPU Canvas.
 */
data class HoloMark(
    val kind: String, // "ring" | "box" | "arrow" | "line" | "spotlight" | "label" | "badge" | "stat"
    val x: Int,
    val y: Int,
    val x2: Int = x,
    val y2: Int = y,
    val w: Int = 140,
    val h: Int = 100,
    val r: Int = 72,
    val number: Int = 0,
    val title: String = "",
    val detail: String = "",
    val tone: HoloTone = HoloTone.CYAN
)

/**
 * One timed step of holographic explanation choreography synced with speech.
 */
data class HoloBeat(
    val say: String,
    val marks: List<HoloMark> = emptyList(),
    val holdMs: Long = 2800L
)

/**
 * Small crisp monospace telemetry stat chip (e.g. `BORN` -> `28 Jun 1971`, `TEETH` -> `30 Total`).
 */
data class HoloStat(
    val label: String,
    val value: String,
    val tone: HoloTone = HoloTone.CYAN
)

/**
 * Complete Iron-Man transparent glassmorphic visual HUD payload.
 * Can display either:
 *   - A floating dossier with real fetched photos + animated callout diagrams
 *   - A transparent live-screen overlay annotating the actual phone display behind it
 */
data class HoloDossier(
    val id: String = System.currentTimeMillis().toString(),
    val code: String = "HUD // 01",
    val title: String,
    val subtitle: String = "",
    val summary: String = "",
    val stats: List<HoloStat> = emptyList(),
    val photos: List<RichMediaImage> = emptyList(),
    val beats: List<HoloBeat> = emptyList(),
    val sourceUrl: String = "",
    val isScreenAnalysis: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val brief: ai.skydive.agent.brain.VisualBrief? = null
)

object HoloSceneParser {

    private const val MAX_BEATS = 8
    private const val MAX_MARKS_PER_BEAT = 12
    private const val MAX_STATS = 4

    private val ALLOWED_KINDS = setOf(
        "ring", "circle", "box", "rect", "arrow", "line", "spotlight", "label", "badge", "stat"
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun normalizeKind(raw: String?): String = when (raw?.trim()?.lowercase(Locale.US)) {
        "circle", "ring", "reticle", "dot", "point" -> "ring"
        "box", "rect", "frame", "bracket" -> "box"
        "arrow", "pointer", "vector" -> "arrow"
        "line", "leader", "connector" -> "line"
        "spotlight", "focus", "glow" -> "spotlight"
        "badge", "num", "number", "step" -> "badge"
        "stat", "metric", "kpi" -> "stat"
        else -> "label"
    }

    /**
     * Forgiving zero-eval parser for LLM-emitted holographic scene JSON.
     * Strips markdown code fences, clamps coordinates to 0..1000, caps item counts,
     * and gracefully handles missing optional fields.
     */
    fun parseDossierJson(rawInput: String, fallbackTitle: String = "LIVE SCAN"): HoloDossier? {
        val cleaned = extractJsonObjectText(rawInput) ?: return null
        val root = runCatching { json.parseToJsonElement(cleaned).jsonObject }.getOrNull() ?: return null

        val title = root.str("title").ifBlank { fallbackTitle }.take(48)
        val subtitle = root.str("subtitle").take(64)
        val code = root.str("code").ifBlank { "HUD // LIVE" }.take(24)
        val summary = root.str("summary").take(420)
        val isScreen = root["is_screen"]?.jsonPrimitive?.contentOrNull?.equals("true", ignoreCase = true) == true

        val stats = parseStats(root["stats"])
        val beats = parseBeats(root["beats"])
        if (beats.isEmpty()) {
            val loneMarks = parseMarks(root["marks"])
            if (loneMarks.isEmpty() && summary.isBlank()) return null
            return HoloDossier(
                code = code,
                title = title,
                subtitle = subtitle,
                summary = summary,
                stats = stats,
                beats = listOf(HoloBeat(say = summary.ifBlank { title }, marks = loneMarks)),
                isScreenAnalysis = isScreen
            )
        }

        return HoloDossier(
            code = code,
            title = title,
            subtitle = subtitle,
            summary = summary.ifBlank { beats.first().say },
            stats = stats,
            beats = beats,
            isScreenAnalysis = isScreen
        )
    }

    /**
     * Parses a bare JSON array of callout beats (used for vision responses annotating a screen/photo).
     */
    fun parseBeatsJson(rawInput: String): List<HoloBeat> {
        val s = rawInput.trim()
            .replace(Regex("^```[a-zA-Z0-9_-]*\\s*"), "")
            .replace(Regex("\\s*```$"), "")
            .trim()
        val objAttempt = runCatching { json.parseToJsonElement(s).jsonObject }.getOrNull()
        if (objAttempt != null) {
            return parseBeats(objAttempt["beats"]).ifEmpty {
                val marks = parseMarks(objAttempt["marks"])
                if (marks.isNotEmpty()) listOf(HoloBeat(objAttempt.str("say").ifBlank { objAttempt.str("summary") }, marks))
                else emptyList()
            }
        }
        val arrStart = s.indexOf('[')
        val arrEnd = s.lastIndexOf(']')
        if (arrStart >= 0 && arrEnd > arrStart) {
            val arr = runCatching { json.parseToJsonElement(s.substring(arrStart, arrEnd + 1)).jsonArray }.getOrNull()
            if (arr != null) return parseBeats(arr)
        }
        return emptyList()
    }

    /**
     * Converts a verified [RichExplanationCard] into a full Iron-Man glassmorphic [HoloDossier].
     */
    fun fromRichCard(card: RichExplanationCard, extraBeats: List<HoloBeat> = emptyList()): HoloDossier {
        val stats = buildList {
            card.stats.forEach { (label, valText) ->
                if (size < MAX_STATS && label.isNotBlank() && valText.isNotBlank()) {
                    add(
                        HoloStat(
                            label = label.uppercase(Locale.US).take(16),
                            value = valText.take(26),
                            tone = when (size) {
                                0 -> HoloTone.CYAN
                                1 -> HoloTone.AMBER
                                2 -> HoloTone.EMERALD
                                else -> HoloTone.VIOLET
                            }
                        )
                    )
                }
            }
            if (isEmpty() && card.highlights.isNotEmpty()) {
                card.highlights.take(3).forEachIndexed { idx, h ->
                    val parts = h.split(":", limit = 2)
                    if (parts.size == 2) {
                        add(HoloStat(parts[0].trim().uppercase(Locale.US).take(14), parts[1].trim().take(24), if (idx == 0) HoloTone.CYAN else HoloTone.AMBER))
                    } else {
                        add(HoloStat("FACT 0${idx + 1}", h.trim().take(24), if (idx == 0) HoloTone.CYAN else HoloTone.EMERALD))
                    }
                }
            }
        }

        val sentences = card.summary
            .replace("\n\n", " ")
            .replace("\n", " ")
            .split(Regex("(?<=[.!?।])\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        // Clean executive briefing beats — NEVER put sci-fi circles over a portrait's face!
        // 3-pass neon callouts are reserved strictly for live screen analysis (`isScreenAnalysis = true`).
        val beats = if (extraBeats.isNotEmpty()) {
            extraBeats
        } else {
            sentences.take(4).map { sent ->
                HoloBeat(
                    say = sent.take(220),
                    marks = emptyList(),
                    holdMs = (sent.length * 46L).coerceIn(2600L, 6500L)
                )
            }
        }

        val headerCode = if (card.sectionLabel.isNotBlank()) {
            card.sectionLabel.uppercase(Locale.US).take(22)
        } else {
            "BRIEFING · VERIFIED"
        }
        return HoloDossier(
            code = headerCode,
            title = card.title.take(44),
            subtitle = card.subtitle.take(62),
            summary = card.summary.take(560),
            stats = stats,
            photos = card.images,
            beats = beats.ifEmpty { listOf(HoloBeat(card.spokenSummary.ifBlank { card.title })) },
            sourceUrl = card.sourceUrl,
            isScreenAnalysis = false
        )
    }

    private fun parseStats(el: JsonElement?): List<HoloStat> {
        val arr = el as? JsonArray ?: return emptyList()
        return arr.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val lbl = obj.str("label").uppercase(Locale.US).take(16)
            val v = obj.str("value").take(28)
            if (lbl.isBlank() || v.isBlank()) null
            else HoloStat(lbl, v, HoloTone.fromName(obj.str("tone")))
        }.take(MAX_STATS)
    }

    private fun parseBeats(el: JsonElement?): List<HoloBeat> {
        val arr = el as? JsonArray ?: return emptyList()
        return arr.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val say = obj.str("say").ifBlank { obj.str("caption") }.take(220)
            val marks = parseMarks(obj["marks"])
            val hold = (obj["hold_ms"]?.jsonPrimitive?.intOrNull?.toLong() ?: 2800L).coerceIn(1600L, 10_000L)
            if (say.isBlank() && marks.isEmpty()) null else HoloBeat(say, marks, hold)
        }.take(MAX_BEATS)
    }

    private fun parseMarks(el: JsonElement?): List<HoloMark> {
        val arr = el as? JsonArray ?: return emptyList()
        return arr.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val rawKind = normalizeKind(obj.str("kind"))
            if (rawKind !in ALLOWED_KINDS) return@mapNotNull null
            val x = obj.coord("x", 500)
            val y = obj.coord("y", 500)
            val x2 = obj.coord("x2", x)
            val y2 = obj.coord("y2", y)
            val w = obj.coord("w", 160).coerceIn(24, 960)
            val h = obj.coord("h", 110).coerceIn(24, 960)
            val r = obj.coord("r", 72).coerceIn(18, 320)
            val num = (obj["n"]?.jsonPrimitive?.intOrNull ?: obj["number"]?.jsonPrimitive?.intOrNull ?: 0).coerceIn(0, 99)
            HoloMark(
                kind = rawKind,
                x = x,
                y = y,
                x2 = x2,
                y2 = y2,
                w = w,
                h = h,
                r = r,
                number = num,
                title = obj.str("title").ifBlank { obj.str("label") }.take(40),
                detail = obj.str("detail").ifBlank { obj.str("text") }.take(90),
                tone = HoloTone.fromName(obj.str("tone"))
            )
        }.take(MAX_MARKS_PER_BEAT)
    }

    private fun extractJsonObjectText(raw: String): String? {
        val stripped = raw.trim()
            .replace(Regex("^```[a-zA-Z0-9_-]*\\s*"), "")
            .replace(Regex("\\s*```$"), "")
            .trim()
        val start = stripped.indexOf('{')
        val end = stripped.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return stripped.substring(start, end + 1)
    }

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

    private fun JsonObject.coord(key: String, fallback: Int): Int {
        val f = this[key]?.jsonPrimitive?.floatOrNull ?: return fallback
        // Auto-scale 0..1 floats to 0..1000 normalized grid if a model outputs fractions
        val scaled = if (f in 0.0f..1.0f && (key == "x" || key == "y" || key == "x2" || key == "y2")) f * 1000f else f
        return scaled.toInt().coerceIn(0, 1000)
    }
}
