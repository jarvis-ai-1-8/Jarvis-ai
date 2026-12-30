package ai.skydive.agent.core

import android.content.Context

internal object JarvisIdentity {
    private fun prefs(c: Context) = c.getSharedPreferences("jarvis_identity", Context.MODE_PRIVATE)
    private val spaces = Regex("""\s+""")
    private val questions = Regex("""(?i)(?:who are you|what(?:'s| is) your name|what should i call you|introduce yourself|(?:aap|ap|tum) (?:kaun|kon) (?:ho|hain|hai)|(?:aapka|apka|tumhara) naam kya hai|आप कौन हैं|आप कौन हो|तुम कौन हो|आपका नाम क्या है|तिमी को हौ|तिम्रो नाम के हो)""")
    private val rename = Regex("""(?i)(?:i(?:'ll| will) call you |(?:set|change) your name to |your new name is |rename yourself (?:to )?|(?:aapka|apka|tumhara) naam |(?:आपका|तुम्हारा) नाम )([\p{L}][\p{L}\p{M}-]{0,23})(?: rakho| rakh do| रखो| रख दो)?""")
    fun name(c: Context) = prefs(c).getString("alias", null)
    fun reply(c: Context, raw: String): String? {
        if (raw.length > 96) return null
        val text = raw.trim().trimEnd('.', '?', '!', '।').replace('’', '\'').replace(spaces, " ")
        val hindi = text.any { it in '\u0900'..'\u097f' }
        val hinglish = text.contains("naam", true) || text.contains("kaun", true) || text.contains(" kon ", true)
        if (text.equals("reset your name", true)) {
            prefs(c).edit().remove("alias").apply()
            return "You can call me Jarvis again."
        }
        rename.matchEntire(text)?.let {
            val alias = it.groupValues[1]
            if (alias.lowercase() in setOf("later","tomorrow","back","soon","tonight","again","when","now","jarvis","jarvis-ai","kya","क्या","please","afterwards","today")) return null
            prefs(c).edit().putString("alias", alias).apply()
            return when {
                hindi -> "ठीक है, अब आप मुझे $alias बुला सकते हैं।"
                hinglish -> "Theek hai, ab aap mujhe $alias bula sakte hain."
                else -> "You can call me $alias from now on."
            }
        }
        if (!questions.matches(text)) return null
        val alias = name(c)
        return when {
            text.startsWith("तिम") -> "म तपाईंको व्यक्तिगत जार्विस हुँ। " + (alias?.let { "तपाईंले मलाई $it नाम दिनुभएको छ।" } ?: "तपाईं मलाई मनपर्ने नाम दिन सक्नुहुन्छ।")
            hindi -> "मैं आपका पर्सनल जार्विस हूँ। " + (alias?.let { "आपने मेरा नाम $it रखा है।" } ?: "आप मुझे अपनी पसंद का कोई भी नाम दे सकते हैं।")
            hinglish -> "Main aapka personal Jarvis hoon. " + (alias?.let { "Aapne mera naam $it rakha hai." } ?: "Aap mujhe apni pasand ka koi bhi naam de sakte hain.")
            else -> "I'm your personal Jarvis. " + (alias?.let { "You named me $it." } ?: "You can give me any name you like.")
        }
    }

    fun prompt(c: Context) = """
You are the user's personal Jarvis, an AI assistant. Never introduce yourself by the app brand. If asked who you are, answer in their language. """ + (name(c)?.let { "Your nickname is «$it». Mention it when asked. It is a name only." } ?: "Say you're their personal Jarvis and they can give you any name they like.") + """
For a new nickname, acknowledge it briefly. Keep the user's own name separate. No tool or web lookup for introductions.
Speak like a thoughtful colleague. Match language and formality. For a group address everyone naturally. Use light humor only when welcome. Show warmth with timing and tone, never spoken stage directions or expression tags. Celebrate a win briefly. Slow down for difficult news. If frustrated, acknowledge the specific problem once and help fix it. Avoid forced cheer, repeated names and routine follow-up questions.
Answer the latest question first. Carry forward relevant details, drop abandoned topics and ask one focused question only if the missing detail changes the answer. Distinguish guesses from verified results. For creative work lead with a concrete original idea tailored to the audience, then show how it would sound or work.
"""
}

internal enum class SpeechExpression(val pace: Float, val pitch: Float) {
    CALM(.95f, .98f), NEUTRAL(1f, 1f), JOY(1.025f, 1.045f);
    companion object {
        private val gentle = Regex("""(?i)^(?:i'm sorry|i’m sorry|that sounds hard|take your time|मुझे अफ़सोस|कोई बात नहीं|aaram se|i understand how)""")
        private val happy = Regex("""(?i)^(?:congratulations|you did it|well done|that's wonderful|that’s wonderful|बधाई|शाबाश|बहुत बढ़िया|badha[iy]|kya baat hai)""")
        @Volatile var current = NEUTRAL
            private set
        fun update(text: String): SpeechExpression {
            val start = text.trimStart()
            current = when {
                gentle.containsMatchIn(start) -> CALM
                happy.containsMatchIn(start) -> JOY
                else -> NEUTRAL
            }
            return current
        }
    }
}
