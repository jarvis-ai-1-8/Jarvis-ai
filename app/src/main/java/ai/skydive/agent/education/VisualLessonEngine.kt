package ai.skydive.agent.education

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import java.util.UUID

enum class LessonKind {
    FLASHCARDS,
    NUMBER_GRID,
    TABLE,
    STEPS
}

data class VisualLessonCard(
    val badge: String,
    val title: String,
    val subtitle: String,
    val emoji: String = "",
    val accentHex: Long = 0xFF38BDF8L,
    val example: String = "",
    val phonetic: String = "",
    val numericValue: Int? = null,
    val imageDataUri: String = "",
    val videoUrl: String = "",
    val mediaPending: Boolean = false,
    val transparent: Boolean = false
)

data class VisualLesson(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val subtitle: String,
    val kind: LessonKind,
    val cards: List<VisualLessonCard>,
    val activeIndex: Int = 0,
    val spokenIntro: String = "",
    val rangeStart: Int = 1,
    val rangeEnd: Int = cards.size,
    val mediaStatus: String = ""
) {
    val activeCard: VisualLessonCard?
        get() = cards.getOrNull(activeIndex.coerceIn(0, (cards.size - 1).coerceAtLeast(0)))

    fun spokenLineFor(index: Int = activeIndex): String {
        val c = cards.getOrNull(index) ?: return title
        return when (kind) {
            LessonKind.FLASHCARDS -> buildString {
                if (c.badge.length == 1) append("${c.badge} for ${c.title}")
                else append(c.title)
                if (c.example.isNotBlank()) append(". ${c.example}")
            }
            LessonKind.NUMBER_GRID -> "${c.badge}. ${c.title}"
            LessonKind.TABLE -> "${c.badge} equals ${c.title}"
            LessonKind.STEPS -> "${c.badge}: ${c.title}. ${c.subtitle}".trim()
        }
    }
}

object VisualLessonState {
    private val _lesson = MutableStateFlow<VisualLesson?>(null)
    val lesson: StateFlow<VisualLesson?> = _lesson.asStateFlow()

    fun show(newLesson: VisualLesson) {
        if (newLesson.cards.isEmpty()) return
        val safeIdx = newLesson.activeIndex.coerceIn(0, newLesson.cards.lastIndex)
        _lesson.value = newLesson.copy(activeIndex = safeIdx)
    }

    fun setIndex(index: Int): VisualLesson? {
        val cur = _lesson.value ?: return null
        if (cur.cards.isEmpty()) return null
        val next = cur.copy(activeIndex = index.coerceIn(0, cur.cards.lastIndex))
        _lesson.value = next
        return next
    }

    fun step(delta: Int): VisualLesson? {
        val cur = _lesson.value ?: return null
        if (cur.cards.isEmpty()) return null
        val target = (cur.activeIndex + delta).coerceIn(0, cur.cards.lastIndex)
        return setIndex(target)
    }

    fun jumpToLabel(rawLabel: String): VisualLesson? {
        val cur = _lesson.value ?: return null
        val q = rawLabel.trim().lowercase(Locale.US)
        if (q.isEmpty()) return cur
        val idx = cur.cards.indexOfFirst {
            it.badge.equals(q, ignoreCase = true) ||
                it.title.equals(q, ignoreCase = true) ||
                (q.toIntOrNull() != null && it.numericValue == q.toIntOrNull())
        }.takeIf { it >= 0 } ?: cur.cards.indexOfFirst {
            it.title.lowercase(Locale.US).contains(q) || it.badge.lowercase(Locale.US).contains(q)
        }
        return if (idx >= 0) setIndex(idx) else cur
    }

    fun dismiss() {
        _lesson.value = null
    }

    fun setMediaStatus(status: String) {
        val cur = _lesson.value ?: return
        _lesson.value = cur.copy(mediaStatus = status)
    }

    fun markCardPending(cardBadge: String, mediaType: String = "image"): VisualLesson? {
        val cur = _lesson.value ?: return null
        val idx = cur.cards.indexOfFirst { it.badge.equals(cardBadge, ignoreCase = true) }
            .takeIf { it >= 0 } ?: cur.activeIndex
        val updated = cur.cards.toMutableList()
        updated[idx] = updated[idx].copy(mediaPending = true)
        val status = if (mediaType == "video") "Generating explanation video via Google Flow…"
        else "Generating transparent image via Google Flow…"
        val next = cur.copy(cards = updated, mediaStatus = status)
        _lesson.value = next
        return next
    }

    /**
     * Safely attaches a Google Flow transparent PNG (data URI) or HTTPS video URL
     * delivered by AntiGem MCP directly into the active lesson card without losing index.
     */
    fun attachMedia(
        lessonId: String = "",
        cardBadge: String = "",
        cardIndex: Int? = null,
        imageDataUri: String = "",
        videoUrl: String = "",
        status: String = ""
    ): Boolean {
        val cur = _lesson.value ?: return false
        if (lessonId.isNotBlank() && cur.id != lessonId) return false
        val safeImage = imageDataUri.trim().takeIf {
            it.length in 64..2_800_000 &&
                (it.startsWith("data:image/png;base64,") || it.startsWith("data:image/webp;base64,") || it.startsWith("data:image/jpeg;base64,"))
        }.orEmpty()
        val safeVideo = videoUrl.trim().takeIf {
            it.startsWith("https://") && it.length <= 2048
        }.orEmpty()
        if (safeImage.isEmpty() && safeVideo.isEmpty()) return false

        val targetIdx = when {
            cardIndex != null && cardIndex in cur.cards.indices -> cardIndex
            cardBadge.isNotBlank() -> cur.cards.indexOfFirst {
                it.badge.equals(cardBadge, ignoreCase = true) || it.title.equals(cardBadge, ignoreCase = true)
            }
            else -> cur.activeIndex
        }
        if (targetIdx !in cur.cards.indices) return false
        val updated = cur.cards.toMutableList()
        val old = updated[targetIdx]
        updated[targetIdx] = old.copy(
            imageDataUri = safeImage.ifEmpty { old.imageDataUri },
            videoUrl = safeVideo.ifEmpty { old.videoUrl },
            mediaPending = false,
            transparent = safeImage.startsWith("data:image/png;base64,") || old.transparent
        )
        _lesson.value = cur.copy(
            cards = updated,
            mediaStatus = status.ifBlank { if (safeImage.isNotEmpty()) "Transparent visual ready" else "Video ready" }
        )
        return true
    }
}

/**
 * $0 Offline-Capable Visual Education & Flashcard Engine.
 * Turns any teaching request (A to Z / Apple to Zebra, 1 to 100 counting, tables,
 * colors, shapes, solar system, or custom AI-generated lesson cards) into an interactive
 * 60-120fps visual card deck usable in Live Voice Calls, Chat, and all 3 build flavors
 * with zero overlay permission required.
 */
object VisualLessonEngine {

    private val PALETTE = longArrayOf(
        0xFFEF4444L, // coral red
        0xFFF97316L, // tangerine
        0xFFEAB308L, // amber gold
        0xFF22C55EL, // emerald
        0xFF06B6D4L, // cyan
        0xFF3B82F6L, // cobalt
        0xFF8B5CF6L, // violet
        0xFFEC4899L  // rose
    )

    private val ALPHABET: List<VisualLessonCard> = listOf(
        VisualLessonCard("A", "Apple", "Vowel · First Letter", "🍎", 0xFFEF4444L, "A sweet red apple.", "A says /æ/"),
        VisualLessonCard("B", "Ball", "Consonant", "⚽", 0xFF3B82F6L, "Bounce the big ball.", "B says /b/"),
        VisualLessonCard("C", "Cat", "Consonant", "🐱", 0xFFF97316L, "The cute cat says meow.", "C says /k/"),
        VisualLessonCard("D", "Dog", "Consonant", "🐶", 0xFF8B5CF6L, "A loyal playful dog.", "D says /d/"),
        VisualLessonCard("E", "Elephant", "Vowel", "🐘", 0xFF06B6D4L, "A huge friendly elephant.", "E says /e/"),
        VisualLessonCard("F", "Fish", "Consonant", "🐟", 0xFF0EA5E9L, "The fish swims in water.", "F says /f/"),
        VisualLessonCard("G", "Grapes", "Consonant", "🍇", 0xFF9333EAL, "A bunch of juicy grapes.", "G says /g/"),
        VisualLessonCard("H", "House", "Consonant", "🏠", 0xFFEAB308L, "A warm happy house.", "H says /h/"),
        VisualLessonCard("I", "Ice Cream", "Vowel", "🍦", 0xFFEC4899L, "Cold yummy ice cream.", "I says /aɪ/"),
        VisualLessonCard("J", "Joker", "Consonant", "🃏", 0xFF6366F1L, "A funny smiling joker.", "J says /dʒ/"),
        VisualLessonCard("K", "Kite", "Consonant", "🪁", 0xFF14B8A6L, "Fly a kite in the sky.", "K says /k/"),
        VisualLessonCard("L", "Lion", "Consonant", "🦁", 0xFFF59E0BL, "The lion is the king.", "L says /l/"),
        VisualLessonCard("M", "Mango", "Consonant", "🥭", 0xFFFACC15L, "Sweet golden mango.", "M says /m/"),
        VisualLessonCard("N", "Nest", "Consonant", "🪹", 0xFF84CC16L, "Birds sleep in a nest.", "N says /n/"),
        VisualLessonCard("O", "Orange", "Vowel", "🍊", 0xFFFB923CL, "A bright round orange.", "O says /ɒ/"),
        VisualLessonCard("P", "Parrot", "Consonant", "🦜", 0xFF22C55EL, "A green talking parrot.", "P says /p/"),
        VisualLessonCard("Q", "Queen", "Consonant", "👑", 0xFFA855F7L, "The queen wears a crown.", "Q says /kw/"),
        VisualLessonCard("R", "Rabbit", "Consonant", "🐰", 0xFFF43F5EL, "The rabbit hops fast.", "R says /r/"),
        VisualLessonCard("S", "Sun", "Consonant", "☀️", 0xFFEAB308L, "The sun shines bright.", "S says /s/"),
        VisualLessonCard("T", "Tiger", "Consonant", "🐯", 0xFFEA580CL, "A strong striped tiger.", "T says /t/"),
        VisualLessonCard("U", "Umbrella", "Vowel", "☂️", 0xFF3B82F6L, "Keep dry in the rain.", "U says /ʌ/"),
        VisualLessonCard("V", "Violin", "Consonant", "🎻", 0xFF8B5CF6L, "Play sweet violin music.", "V says /v/"),
        VisualLessonCard("W", "Watch", "Consonant", "⌚", 0xFF06B6D4L, "A watch tells the time.", "W says /w/"),
        VisualLessonCard("X", "Xylophone", "Consonant", "🎵", 0xFF10B981L, "Tap colorful music bars.", "X says /z/"),
        VisualLessonCard("Y", "Yak", "Consonant", "🐂", 0xFF78716CL, "A fluffy mountain yak.", "Y says /j/"),
        VisualLessonCard("Z", "Zebra", "Consonant · Last Letter", "🦓", 0xFF64748BL, "Black and white stripes.", "Z says /z/")
    )

    private val ONES = arrayOf(
        "Zero", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine",
        "Ten", "Eleven", "Twelve", "Thirteen", "Fourteen", "Fifteen", "Sixteen", "Seventeen", "Eighteen", "Nineteen"
    )
    private val TENS = arrayOf(
        "", "", "Twenty", "Thirty", "Forty", "Fifty", "Sixty", "Seventy", "Eighty", "Ninety"
    )

    fun numberToWords(n: Int): String = when {
        n < 0 -> "Minus ${numberToWords(-n)}"
        n < 20 -> ONES[n]
        n < 100 -> {
            val t = TENS[n / 10]
            val o = n % 10
            if (o == 0) t else "$t-${ONES[o]}"
        }
        n == 100 -> "One Hundred"
        n < 1000 -> {
            val h = "${ONES[n / 100]} Hundred"
            val rem = n % 100
            if (rem == 0) h else "$h ${numberToWords(rem)}"
        }
        else -> n.toString()
    }

    fun buildAlphabetLesson(startLetter: Char = 'A', endLetter: Char = 'Z'): VisualLesson {
        val s = startLetter.uppercaseChar().coerceIn('A', 'Z')
        val e = endLetter.uppercaseChar().coerceIn(s, 'Z')
        val slice = ALPHABET.filter { it.badge.first() in s..e }
        val isFull = s == 'A' && e == 'Z'
        return VisualLesson(
            title = if (isFull) "A to Z · Apple to Zebra" else "$s to $e Alphabet",
            subtitle = if (isFull) "Tap any letter or press Play to learn visually" else "${slice.size} letters with pictures & sounds",
            kind = LessonKind.FLASHCARDS,
            cards = slice,
            spokenIntro = if (isFull) {
                "Let's learn A to Z visually! Starting with A for Apple."
            } else {
                "Let's learn letters $s to $e visually! Starting with ${slice.first().badge} for ${slice.first().title}."
            }
        )
    }

    fun buildNumberLesson(start: Int = 1, end: Int = 100): VisualLesson {
        val s = start.coerceIn(0, 999)
        val e = end.coerceIn(s, (s + 119).coerceAtMost(1000))
        val cards = (s..e).mapIndexed { idx, n ->
            val tensBucket = (n / 10) % PALETTE.size
            val dots = if (n in 1..10) "●".repeat(n) else if (n % 10 == 0) "Ten-step milestone ⭐" else ""
            VisualLessonCard(
                badge = n.toString(),
                title = numberToWords(n),
                subtitle = if (n % 2 == 0) "Even number" else "Odd number",
                emoji = if (n % 10 == 0 && n > 0) "⭐" else "",
                accentHex = PALETTE[tensBucket],
                example = dots,
                numericValue = n
            )
        }
        return VisualLesson(
            title = "Counting $s to $e",
            subtitle = "Tap any number to see its spelling & highlight it",
            kind = LessonKind.NUMBER_GRID,
            cards = cards,
            rangeStart = s,
            rangeEnd = e,
            spokenIntro = "Here is the visual counting chart from $s to $e! Tap any number to hear and see it."
        )
    }

    fun buildTableLesson(number: Int, upTo: Int = 10): VisualLesson {
        val n = number.coerceIn(1, 30)
        val limit = upTo.coerceIn(5, 20)
        val cards = (1..limit).map { i ->
            val prod = n * i
            val addHint = if (i <= 5) List(i) { n.toString() }.joinToString(" + ") + " = $prod" else "$n added $i times"
            VisualLessonCard(
                badge = "$n × $i",
                title = prod.toString(),
                subtitle = numberToWords(prod),
                emoji = if (i == limit) "🏆" else "",
                accentHex = PALETTE[(i - 1) % PALETTE.size],
                example = addHint,
                numericValue = prod
            )
        }
        return VisualLesson(
            title = "Table of $n",
            subtitle = "Visual multiplication steps ($n × 1 to $n × $limit)",
            kind = LessonKind.TABLE,
            cards = cards,
            spokenIntro = "Here is the table of $n visually! Let's start with $n times 1 equals $n."
        )
    }

    fun buildColorsLesson(): VisualLesson = VisualLesson(
        title = "Colors Flashcards",
        subtitle = "Learn bright colors with real-world examples",
        kind = LessonKind.FLASHCARDS,
        cards = listOf(
            VisualLessonCard("RED", "Red", "Warm primary color", "🍓", 0xFFEF4444L, "Like apples & strawberries."),
            VisualLessonCard("BLUE", "Blue", "Cool primary color", "🌊", 0xFF3B82F6L, "Like the sky & ocean."),
            VisualLessonCard("YELLOW", "Yellow", "Bright primary color", "🌻", 0xFFEAB308L, "Like sunflowers & the sun."),
            VisualLessonCard("GREEN", "Green", "Fresh nature color", "🌿", 0xFF22C55EL, "Like leaves & grass."),
            VisualLessonCard("ORANGE", "Orange", "Energetic warm color", "🍊", 0xFFF97316L, "Like oranges & carrots."),
            VisualLessonCard("PURPLE", "Purple", "Royal cool color", "🍇", 0xFF8B5CF6L, "Like grapes & lavender."),
            VisualLessonCard("PINK", "Pink", "Soft happy color", "🌸", 0xFFEC4899L, "Like cherry blossoms.")
        ),
        spokenIntro = "Let's learn colors visually! First is Red, like a strawberry."
    )

    fun buildShapesLesson(): VisualLesson = VisualLesson(
        title = "Shapes Flashcards",
        subtitle = "Count sides & spot shapes around you",
        kind = LessonKind.FLASHCARDS,
        cards = listOf(
            VisualLessonCard("0 SIDES", "Circle", "Round with no corners", "⚪", 0xFF38BDF8L, "Like a wheel, clock, or ball."),
            VisualLessonCard("3 SIDES", "Triangle", "3 straight sides & 3 corners", "🔺", 0xFFEF4444L, "Like a pizza slice or roof."),
            VisualLessonCard("4 SIDES", "Square", "4 equal sides & corners", "🟦", 0xFF3B82F6L, "Like a chessboard square."),
            VisualLessonCard("4 SIDES", "Rectangle", "Opposite sides are equal", "▬", 0xFF22C55EL, "Like a book, door, or phone."),
            VisualLessonCard("5 POINTS", "Star", "Sparkly pointed shape", "⭐", 0xFFEAB308L, "Shining in the night sky."),
            VisualLessonCard("6 SIDES", "Hexagon", "6 equal sides", "⬡", 0xFF8B5CF6L, "Like a beehive honeycomb.")
        ),
        spokenIntro = "Let's explore shapes visually! First is a Circle with zero corners."
    )

    fun buildSolarSystemLesson(): VisualLesson = VisualLesson(
        title = "Solar System",
        subtitle = "The 8 planets orbiting our Sun",
        kind = LessonKind.STEPS,
        cards = listOf(
            VisualLessonCard("SUN", "Sun", "Giant glowing star at the center", "☀️", 0xFFEAB308L, "Gives Earth light and heat."),
            VisualLessonCard("1", "Mercury", "Closest & smallest planet", "☿", 0xFF94A3B8L, "Super hot days, freezing nights."),
            VisualLessonCard("2", "Venus", "Hottest bright planet", "🟡", 0xFFF59E0BL, "Covered in thick golden clouds."),
            VisualLessonCard("3", "Earth", "Our living blue home", "🌍", 0xFF3B82F6L, "Water, air, and life."),
            VisualLessonCard("4", "Mars", "The dusty Red Planet", "🔴", 0xFFEF4444L, "Home to giant volcano Olympus Mons."),
            VisualLessonCard("5", "Jupiter", "Biggest planet in our system", "🪐", 0xFFF97316L, "Has the famous Great Red Spot storm."),
            VisualLessonCard("6", "Saturn", "Famous for icy rings", "💍", 0xFFEAB308L, "Thousands of sparkling ice rings."),
            VisualLessonCard("7", "Uranus", "Ice giant tilted on its side", "🧊", 0xFF06B6D4L, "Pale cyan chilly world."),
            VisualLessonCard("8", "Neptune", "Farthest windy blue planet", "🔵", 0xFF6366F1L, "Fastest winds in the solar system.")
        ),
        spokenIntro = "Welcome to our Solar System! Everything orbits around the Sun."
    )

    private val lessonCue = Regex(
        """(?<![\p{L}\p{M}])(?:teach(?:er)?|learn|visual(?:ly)?|explain|show|(?:key\s*|flash\s*)?cards?|sikha(?:o)?|dikha(?:o)?|samjha(?:o)?|padhao|सिखाओ|सिकाओ|दिखाओ|समझाओ|पढ़ाओ|विजुअल(?:ली)?|विज़ुअली|टीचर|कार्ड|सिकाउनुहोस्|देखाउनुहोस्)(?![\p{L}\p{M}])"""
    )
    private val alphabetAliases = buildMap {
        for (card in ALPHABET) {
            val letter = card.badge.first()
            put(card.title.lowercase(Locale.US), letter)
            put(card.badge.lowercase(Locale.US), letter)
        }
        put("एप्पल", 'A'); put("एपल", 'A'); put("ऐप्पल", 'A'); put("सेब", 'A')
        put("बॉल", 'B'); put("कैट", 'C'); put("डॉग", 'D')
        put("एलिफेंट", 'E'); put("एलिफैंट", 'E'); put("एलिफेन्ट", 'E'); put("हाथी", 'E')
        put("ज़ेब्रा", 'Z'); put("जेब्रा", 'Z')
    }
    private val alphabetRange by lazy {
        val item = alphabetAliases.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        Regex("""(?<![\p{L}\p{M}])($item)\s*(?:to|through|se|से|टू|देखि|[-–—])\s*($item)(?![\p{L}\p{M}])""")
    }
    private val noCardsCue = Regex(
        """(?:\bno cards\b|\bwithout (?:any )?(?:flash\s*)?cards?\b|\bnot (?:in |as |using )?(?:a )?(?:flash\s*)?cards?\b|मत दिखा|नहीं दिखा)"""
    )
    private val nonLesson = Regex(
        """(?:\b(?:don't|do not|never|no cards|without (?:any )?(?:flash\s*)?cards?|not (?:in |as |using )?(?:a )?(?:flash\s*)?cards?|text only|send|message|search|google|open|whatsapp|youtube)\b|मत दिखा|नहीं दिखा|सिर्फ टेक्स्ट|मैसेज भेज|खोलो)"""
    )
    fun requestedDeck(raw: String): VisualLesson? {
        val text = raw.lowercase(Locale.US).trim()
        if (text.isBlank() || nonLesson.containsMatchIn(text)) return null
        if (text.contains("phone number") || text.contains("contact number") ||
            text.contains("फोन नंबर") || text.contains("मोबाइल नंबर")) return null
        if (!lessonCue.containsMatchIn(text) && !text.contains("alphabet") &&
            !text.contains("गिनती") && !text.contains("पहाड़ा") &&
            text !in setOf("abc", "abcd", "a to z", "a-z", "apple to zebra")) return null
        return matchLocalLesson(text)
    }

    /**
     * Fast offline intent matcher for chat & local voice commands.
     * Matches English, Hinglish, Hindi, and Nepali visual teaching queries in <1 ms.
     */
    fun matchLocalLesson(rawQuery: String): VisualLesson? {
        val low = rawQuery.trim().lowercase(Locale.US)
        if (low.isEmpty() || noCardsCue.containsMatchIn(low) || ai.skydive.agent.brain.BriefingRequest.wantsImage(low)) return null
        val wantsTeaching = lessonCue.containsMatchIn(low)
        val normalized = low.replace(Regex("""\s+"""), " ")
        alphabetRange.find(normalized)?.let { range ->
            val start = alphabetAliases.getValue(range.groupValues[1])
            val end = alphabetAliases.getValue(range.groupValues[2])
            if (start <= end && (wantsTeaching || start == 'A' && end == 'Z' ||
                    range.value == normalized || "alphabet" in normalized)) {
                return buildAlphabetLesson(start, end)
            }
        }
        if (low.contains("a for apple") || low.contains("abcd") || low.contains("abc ") ||
            low == "abc" || low.contains("alphabet") || low.contains("phonics") ||
            low.contains("ए टू ज़ेड") || low.contains("ए टू जेड") || low.contains("ए फॉर एप्पल")) {
            return buildAlphabetLesson()
        }

        // 2. Counting / Numbers: "1 to 100", "1 se 50", "ginti"
        val numRange = Regex("""\b(\d{1,3})\s*(?:to|se|से|-|तक)\s*(\d{1,4})\b""").find(low)
        val mentionsCounting = low.contains("counting") || low.contains("ginti") || low.contains("गिनती") ||
            low.contains("numbers")
        if (numRange != null && (wantsTeaching || mentionsCounting || (numRange.groupValues[1].toIntOrNull() == 1))) {
            val s = numRange.groupValues[1].toIntOrNull() ?: 1
            val e = numRange.groupValues[2].toIntOrNull() ?: 100
            if (e > s && (e - s) <= 120) return buildNumberLesson(s, e)
        }
        if (mentionsCounting && wantsTeaching) return buildNumberLesson(1, 100)

        // 3. Multiplication Tables: "table of 7", "7 ka pahada", "2 times table"
        val tableMatch = Regex("""(?:table\s+of\s+|pahada\s+|पहाड़ा\s*)(\d{1,2})\b|\b(\d{1,2})\s*(?:ka\s+pahada|का\s+पहाड़ा|times\s+table)""").find(low)
        if (tableMatch != null) {
            val n = (tableMatch.groupValues[1].ifBlank { tableMatch.groupValues[2] }).toIntOrNull()
            if (n != null && n in 1..30) return buildTableLesson(n)
        }

        // 4. Built-in visual decks (only when teaching intent is clear)
        if (wantsTeaching) {
            if (low.contains("color") || low.contains("colour") || low.contains("rang ") || low.contains("रंग")) {
                return buildColorsLesson()
            }
            if (low.contains("shape") || low.contains("aakar") || low.contains("आकार")) {
                return buildShapesLesson()
            }
            if (low.contains("solar system") || low.contains("planet") || low.contains("सौर मंडल")) {
                return buildSolarSystemLesson()
            }
        }
        return null
    }

    /**
     * Generates a transparent-ready Google Flow prompt following studio chroma/isolation rules
     * so AntiGem MCP can render with Google Flow and cleanly remove the background into PNG/alpha video.
     */
    fun buildTransparentFlowPrompt(
        topic: String,
        cardBadge: String = "",
        cardTitle: String = "",
        mediaType: String = "image",
        transparent: Boolean = true
    ): String {
        val subject = listOf(cardBadge.takeIf { it.length == 1 }?.let { "letter $it for" }, cardTitle, topic)
            .filterNotNull()
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" ")
            .ifBlank { "educational illustration" }
        return if (mediaType.equals("video", ignoreCase = true)) {
            val bg = if (transparent) {
                "isolated against a pure solid chroma key green studio background (#00FF00) for clean alpha matting, zero green spill, "
            } else {
                "clean bright minimal educational studio backdrop, "
            }
            "Short 4-second smooth educational explanation animation of $subject, ${bg}razor-sharp rim lighting, minimal motion blur, crisp 60fps clarity, friendly 3D illustrated style, zero text clutter, zero watermarks."
        } else {
            val bg = if (transparent) {
                "isolated centered single subject on a pure flat solid white studio background (#FFFFFF) with generous padding for crisp local transparent PNG background removal, zero clipped shadows, "
            } else {
                "clean minimal educational backdrop, "
            }
            "Cute high-craft 3D studio editorial illustration of $subject, ${bg}razor-sharp contour edges, soft rim light, rich vibrant kid-friendly colors, zero embedded text, zero watermarks, 1:1 square icon composition."
        }
    }

    /**
     * Builds a VisualLesson from Gemini Live's `show_visual_lesson` tool arguments.
     * Supports built-in presets (`alphabet`, `counting`, `table`, `colors`, `shapes`, `solar_system`)
     * AND arbitrary AI-authored `cards[]` JSON so ANY education topic works visually!
     */
    fun fromToolArgs(args: JsonObject): VisualLesson {
        val topic = args["topic"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val title = args["title"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val kindRaw = args["kind"]?.jsonPrimitive?.contentOrNull.orEmpty().trim().uppercase(Locale.US)
        val start = args["range_start"]?.jsonPrimitive?.intOrNull ?: 1
        val end = args["range_end"]?.jsonPrimitive?.intOrNull ?: 100
        val tableNum = args["table_number"]?.jsonPrimitive?.intOrNull
        val cardsJson = args["cards"] as? JsonArray

        if (cardsJson != null && cardsJson.isNotEmpty()) {
            val parsedCards = cardsJson.mapIndexedNotNull { idx, elem ->
                val obj = elem as? JsonObject ?: return@mapIndexedNotNull null
                val cTitle = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val cBadge = obj["badge"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    .ifBlank { (idx + 1).toString() }
                if (cTitle.isBlank() && cBadge.isBlank()) return@mapIndexedNotNull null
                val hexStr = obj["color_hex"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    .removePrefix("#")
                val hexLong = hexStr.toLongOrNull(16)?.let {
                    if (hexStr.length <= 6) 0xFF000000L or it else it
                } ?: PALETTE[idx % PALETTE.size]
                VisualLessonCard(
                    badge = cBadge,
                    title = cTitle.ifBlank { cBadge },
                    subtitle = obj["subtitle"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    emoji = obj["emoji"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    accentHex = hexLong,
                    example = obj["example"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    phonetic = obj["phonetic"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                )
            }
            if (parsedCards.isNotEmpty()) {
                val kind = when (kindRaw) {
                    "NUMBER_GRID", "GRID", "COUNTING" -> LessonKind.NUMBER_GRID
                    "TABLE", "MULTIPLICATION" -> LessonKind.TABLE
                    "STEPS", "LIST", "TIMELINE" -> LessonKind.STEPS
                    else -> LessonKind.FLASHCARDS
                }
                return VisualLesson(
                    title = title.ifBlank { topic.ifBlank { "Visual Lesson" } },
                    subtitle = args["subtitle"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        .ifBlank { "${parsedCards.size} visual cards — tap or swipe to explore" },
                    kind = kind,
                    cards = parsedCards,
                    spokenIntro = args["spoken_intro"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        .ifBlank { "Showing ${title.ifBlank { topic }} visually on your screen!" }
                )
            }
        }

        if (tableNum != null && tableNum in 1..30) return buildTableLesson(tableNum)
        val combined = "$topic $title".lowercase(Locale.US)
        matchLocalLesson(combined)?.let { return it }
        if (kindRaw == "NUMBER_GRID" || kindRaw == "COUNTING") return buildNumberLesson(start, end)
        if (combined.contains("alphabet") || combined.contains("a-z") || combined.contains("a to z")) {
            return buildAlphabetLesson()
        }
        return buildAlphabetLesson()
    }
}
