package ai.skydive.agent.automation

import ai.skydive.agent.accessibility.SkydiveAccessibilityService as Screen
import ai.skydive.agent.agent.PhoneAgentBackend
import ai.skydive.agent.service.McpState
import kotlinx.serialization.json.*

internal object VoiceNumbers {
    private val show = setOf("show numbers","number buttons","number screen","show badges","numbers dikhao","number dikhao","नंबर दिखाओ","नम्बर दिखाओ")
    private val prefix = Regex("""(?:click|tap|press|select) (?:on )?(?:number|badge) (\S+)""")
    private val suffix = Regex("""(?:number|नंबर|नम्बर) (\S+) (?:(?:pe|par|पर|पे) )?(?:click|क्लिक|tap|टैप)(?: karo| करो| कर दो)?""")
    private val words = listOf("one two three four five six seven eight nine ten","एक दो तीन चार पाँच छह सात आठ नौ दस","ek do teen char paanch chhe saat aath nau das")
        .flatMap { it.split(" ").mapIndexed { i,s -> s to i+1 } }.toMap()
    fun parse(s:String):ScreenVoice.Numbers? {
        if (s in show) return ScreenVoice.Numbers(null)
        val raw = (prefix.matchEntire(s) ?: suffix.matchEntire(s))?.groupValues?.get(1) ?: return null
        val n = words[raw] ?: raw.takeIf { it.all(Char::isDigit) }?.toIntOrNull() ?: return null
        return if (n in 1..48) ScreenVoice.Numbers(n) else null
    }

    fun run(cmd:ScreenVoice.Numbers, backend:PhoneAgentBackend, active:()->Boolean):String {
        if (!active()) return "Stopped."
        if (cmd.number == null) {
            val result = backend.call("show_numbered_badges",buildJsonObject { put("max_badges",48) })
            if (result.isError) return result.payload["error"]?.jsonPrimitive?.contentOrNull ?: "Unable to number this screen."
            val count = result.payload["count"]?.jsonPrimitive?.intOrNull ?: 0
            if (count == 0) return "No controls found. Try a marked point."
            val names = McpState.highlight.value?.badges.orEmpty().take(5).filter { it.label.isNotBlank() }
                .joinToString(". ") { "${it.number} ${it.label.take(24)}" }
            return "$count controls. $names. Say tap number followed by its number."
        }
        val view = McpState.highlight.value
        val badge = view?.badges?.singleOrNull { it.number == cmd.number }
        val svc = Screen.instance ?: return "Enable Screen Control first."
        if (view == null || badge == null || view.kind != "numbers" ||
            System.currentTimeMillis()-view.createdAtMs !in 0..30000L || view.sourceWindow == null ||
            svc.cursorWindow() != view.sourceWindow) return "Say show numbers again."
        val tree = svc.captureUiTree(220)
        val target = tree.nodes.singleOrNull { n ->
            !n.password && (n.clickable || n.editable) && n.centerX == badge.centerX && n.centerY == badge.centerY &&
                n.copy(id = "") == badge.source?.copy(id = "")
        } ?: return "That control moved. Say show numbers again."
        if (!active() || McpState.highlight.value !== view || svc.cursorWindow() != view.sourceWindow ||
            tree.foregroundPackage != view.sourceWindow.first || tree.nodes.any { it.password && it.focused }) return "Stopped."
        McpState.setHighlight(null)
        val result = backend.call("tap",buildJsonObject {
            put("node_id",target.id)
            put("epoch_id",tree.epochId)
            put("label",target.label.ifBlank { target.hint })
        })
        return result.payload["error"]?.jsonPrimitive?.contentOrNull
            ?: result.payload["detail"]?.jsonPrimitive?.contentOrNull
            ?: if (!result.isError && result.payload["ok"]?.jsonPrimitive?.booleanOrNull == true) "Tapped number ${cmd.number}." else "Tap not confirmed."
    }
}
