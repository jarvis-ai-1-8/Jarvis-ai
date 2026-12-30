package ai.skydive.agent

import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.accessibility.UiTreeSnapshot
import ai.skydive.agent.automation.PromptHandoff
import org.junit.Assert.*
import org.junit.Test

class PromptHandoffTest {
    private fun node(
        id: String = "#1",
        label: String = "",
        hint: String = "",
        resId: String = "com.openai.chatgpt:id/composer",
        left: Int = 24,
        top: Int = 1800,
        right: Int = 900,
        bottom: Int = 1940,
        editable: Boolean = true,
        scrollable: Boolean = false,
        password: Boolean = false,
        focused: Boolean = false
    ) = UiNodeSnapshot(
        id = id,
        label = label,
        hint = hint,
        className = "EditText",
        viewIdResourceName = resId,
        leftPx = left,
        topPx = top,
        rightPx = right,
        bottomPx = bottom,
        normCenterX = ((left + right) / 2f) / 1080f,
        normCenterY = ((top + bottom) / 2f) / 2400f,
        clickable = true,
        editable = editable,
        scrollable = scrollable,
        checked = false,
        focused = focused,
        password = password
    )

    private fun tree(
        pkg: String = PromptHandoff.PACKAGE,
        nodes: List<UiNodeSnapshot>,
        width: Int = 1080,
        height: Int = 2400
    ) = UiTreeSnapshot(
        epochId = 7L,
        foregroundPackage = pkg,
        screenWidth = width,
        screenHeight = height,
        capturedAtMs = 0L,
        nodes = nodes
    )

    @Test fun parsesEnglishSendAndDraftRequests() {
        assertEquals(
            PromptHandoff.Request("create a subscribe button image", send = true),
            PromptHandoff.parse("open ChatGPT and give a prompt to create a subscribe button image")
        )
        assertEquals(
            PromptHandoff.Request("create a logo", send = false),
            PromptHandoff.parse("Please open ChatGPT and write a prompt to create a logo.")
        )
        assertEquals(
            PromptHandoff.Request("create a banner", send = false),
            PromptHandoff.parse("open ChatGPT and give a prompt to create a banner, don't send it")
        )
        assertEquals(
            PromptHandoff.Request("create a banner", send = false),
            PromptHandoff.parse("open ChatGPT and send a prompt to create a banner, do not submit")
        )
        assertEquals(
            PromptHandoff.Request("create a thumbnail", send = false),
            PromptHandoff.parse("open ChatGPT and draft a prompt to create a thumbnail, draft only")
        )
        assertEquals(
            PromptHandoff.Request("create a thumbnail", send = true),
            PromptHandoff.parse("open ChatGPT and write a prompt to create a thumbnail and send")
        )
        assertEquals(
            PromptHandoff.Request("create a minimalist poster", send = true),
            PromptHandoff.parse("open the chatgpt app and ask chatgpt to create a minimalist poster")
        )
        assertEquals(
            PromptHandoff.Request("create an icon", send = false),
            PromptHandoff.parse("open ChatGPT, paste a prompt: create an icon")
        )
    }

    @Test fun parsesHindiAndHinglishRequests() {
        assertEquals(
            PromptHandoff.Request("Create subscribe button image", send = true),
            PromptHandoff.parse("ChatGPT open karo aur subscribe button image banane ka prompt send kar do")
        )
        assertEquals(
            PromptHandoff.Request("Create subscribe button image", send = true),
            PromptHandoff.parse("ChatGPT open karo aur subscribe button image banane ka prompt bhejo")
        )
        assertEquals(
            PromptHandoff.Request("Create subscribe button image", send = false),
            PromptHandoff.parse("ChatGPT open karo aur subscribe button image banane ka prompt likho")
        )
        assertEquals(
            PromptHandoff.Request("Create subscribe button image", send = false),
            PromptHandoff.parse("ChatGPT open karo aur subscribe button image banane ka prompt bhejo, send mat karo")
        )
        assertEquals(
            PromptHandoff.Request("Create subscribe button image", send = false),
            PromptHandoff.parse("ChatGPT open karo aur subscribe button image banane ka prompt bhejo, sirf draft")
        )
        assertEquals(
            PromptHandoff.Request("Create सब्सक्राइब बटन इमेज", send = true),
            PromptHandoff.parse("चैटजीपीटी खोलो और सब्सक्राइब बटन इमेज बनाने का प्रॉम्प्ट भेजो।")
        )
        assertEquals(
            PromptHandoff.Request("Create सब्सक्राइब बटन इमेज", send = false),
            PromptHandoff.parse("चैटजीपीटी खोलो और सब्सक्राइब बटन इमेज बनाने का प्रॉम्प्ट तैयार करो")
        )
    }

    @Test fun rejectsNonHandoffAndOversizedPrompts() {
        assertNull(PromptHandoff.parse("open ChatGPT"))
        assertNull(PromptHandoff.parse("click Settings"))
        assertNull(PromptHandoff.parse("give me a prompt to create a logo"))
        val tooLong = "a".repeat(1501)
        assertNull(PromptHandoff.parse("open ChatGPT and write a prompt: $tooLong"))
    }

    @Test fun selectsOnlyValidChatGptComposer() {
        val composer = node(hint = "Ask anything", resId = "com.openai.chatgpt:id/composer")
        assertEquals(composer, PromptHandoff.editor(tree(nodes = listOf(composer))))

        // Matches placeholder text node nested inside editable container.
        val genericComposer = node(id = "#1", hint = "", label = "", resId = "com.openai.chatgpt:id/field")
        val hintChild = node(
            id = "#2",
            label = "Message ChatGPT...",
            resId = "",
            left = 60,
            top = 1820,
            right = 500,
            bottom = 1900,
            editable = false
        )
        assertEquals(genericComposer, PromptHandoff.editor(tree(nodes = listOf(genericComposer, hintChild))))

        // Rejects wrong package.
        assertNull(PromptHandoff.editor(tree(pkg = "com.whatsapp", nodes = listOf(composer))))
        // Rejects password presence.
        val pwd = node(id = "#9", password = true, editable = true, resId = "pwd", top = 800, bottom = 900)
        assertNull(PromptHandoff.editor(tree(nodes = listOf(composer, pwd))))
        // Rejects multiple editable nodes.
        val second = node(id = "#3", hint = "Search", resId = "search", top = 700, bottom = 800)
        assertNull(PromptHandoff.editor(tree(nodes = listOf(composer, second))))
        // Rejects top search-like position (< 24% screen height), scrollable, or offscreen nodes.
        assertNull(PromptHandoff.editor(tree(nodes = listOf(composer.copy(topPx = 100, bottomPx = 220)))))
        assertNull(PromptHandoff.editor(tree(nodes = listOf(composer.copy(scrollable = true)))))
        assertNull(PromptHandoff.editor(tree(nodes = listOf(composer.copy(rightPx = 1200)))))
    }
}
