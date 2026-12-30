package ai.skydive.agent.capabilities

object SpokenNumberNormalizer {
    private val words = buildMap<String, Int> {
        fun series(start: Int, names: String) {
            names.split(" ").forEachIndexed { index, name -> put(name, start + index) }
        }
        series(0, "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen")
        series(0, "शून्य एक दो तीन चार पाँच छह सात आठ नौ दस ग्यारह बारह तेरह चौदह पंद्रह सोलह सत्रह अठारह उन्नीस बीस इक्कीस बाईस तेईस चौबीस पच्चीस छब्बीस सत्ताईस अट्ठाईस उनतीस तीस इकतीस बत्तीस तैंतीस चौंतीस पैंतीस छत्तीस सैंतीस अड़तीस उनतालीस चालीस इकतालीस बयालीस तैंतालीस चवालीस पैंतालीस छियालीस सैंतालीस अड़तालीस उनचास पचास इक्यावन बावन तिरपन चौवन पचपन छप्पन सत्तावन अट्ठावन उनसठ साठ इकसठ बासठ तिरसठ चौंसठ पैंसठ छियासठ सड़सठ अड़सठ उनहत्तर सत्तर इकहत्तर बहत्तर तिहत्तर चौहत्तर पचहत्तर छिहत्तर सतहत्तर अठहत्तर उन्नासी अस्सी इक्यासी बयासी तिरासी चौरासी पचासी छियासी सत्तासी अट्ठासी नवासी नब्बे इक्यानवे बानवे तिरानवे चौरानवे पचानवे छियानवे सत्तानवे अट्ठानवे निन्यानवे")
        series(0, "सुन्ना एक दुई तीन चार पाँच छ सात आठ नौ दस एघार बाह्र तेह्र चौध पन्ध्र सोह्र सत्र अठार उन्नाइस बीस एक्काइस बाइस तेइस चौबीस पच्चीस छब्बीस सत्ताइस अठ्ठाइस उनन्तीस तीस एकतीस बत्तीस तेत्तीस चौँतीस पैँतीस छत्तीस सैँतीस अठतीस उनन्चालीस चालीस एकचालीस बयालीस त्रिचालीस चवालीस पैँतालीस छयालीस सतचालीस अठचालीस उनन्चास पचास एकाउन्न बाउन्न त्रिपन्न चौवन्न पचपन्न छपन्न सन्ताउन्न अन्ठाउन्न उनन्साठी साठी एकसट्ठी बयसट्ठी त्रिसट्ठी चौसट्ठी पैँसट्ठी छैसट्ठी सतसट्ठी अठसट्ठी उनन्सत्तरी सत्तरी एकहत्तर बहत्तर त्रिहत्तर चौहत्तर पचहत्तर छयहत्तर सतहत्तर अठहत्तर उनासी असी एकासी बयासी त्रियासी चौरासी पचासी छयासी सतासी अठासी उनान्नब्बे नब्बे एकान्नब्बे बयान्नब्बे त्रियान्नब्बे चौरान्नब्बे पन्चान्नब्बे छयान्नब्बे सन्तान्नब्बे अन्ठान्नब्बे उनान्सय")
        series(91, "इक्यानबे बानबे तिरानबे चौरानबे पचानबे छियानबे सत्तानबे अठानबे निन्यानबे")
        series(0, "shunya ek do teen char panch chhe saat aath nau das gyarah barah terah chaudah pandrah solah satrah atharah unnis bees")
        series(91, "ikyanbe banbe tiranbe chauranbe pachanbe chhiyanbe sattanbe athanbe ninyanbe")
        putAll(mapOf("oh" to 0,"o" to 0,"sunya" to 0,"dui" to 2,"tin" to 3,"chaar" to 4,"पांच" to 5,"paanch" to 5,"chha" to 6,"sat" to 7,"ath" to 8,"अट्ठानबे" to 98,"atthanbe" to 98,"बयानबे" to 92,"bayanbe" to 92,"bis" to 20,"tees" to 30,"chalis" to 40,"pachas" to 50,"saath" to 60,"sattar" to 70,"assi" to 80,"nabbe" to 90))
    }
    private val tens = "twenty thirty forty fifty sixty seventy eighty ninety".split(" ")

    fun extractPhoneDigits(rawInput: String): String {
        val tokens = rawInput.lowercase().replace("+", " + ").trim().split(Regex("""[\s,().-]+""")).filter { it.isNotBlank() }
        val out = StringBuilder()
        var i = 0
        while (i < tokens.size) {
            val token = tokens[i++]
            if (token in listOf("+","plus","प्लस") && out.isEmpty()) { out.append('+'); continue }
            val multiplier = when(token) { "double","डबल" -> 2; "triple","ट्रिपल" -> 3; else -> 1 }
            val word = if (multiplier == 1) token else tokens.getOrNull(i++) ?: return ""
            val ten = tens.indexOf(word)
            val digits = when {
                ten >= 0 -> {
                    val unit = tokens.getOrNull(i)?.let(words::get)?.takeIf { it in 1..9 }
                    if (unit != null) i++
                    ((ten + 2) * 10 + (unit ?: 0)).toString()
                }
                word.all { it.isDigit() } -> word.map { it.digitToInt() }.joinToString("")
                else -> words[word]?.toString() ?: return ""
            }
            if (multiplier > 1 && digits.length != 1) return ""
            repeat(multiplier) { out.append(digits) }
        }
        return out.toString().takeIf { it.count(Char::isDigit) in 1..15 }.orEmpty()
    }
}
