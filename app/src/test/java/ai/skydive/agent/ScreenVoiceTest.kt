package ai.skydive.agent

import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.accessibility.UiTreeSnapshot
import ai.skydive.agent.automation.PromptHandoff
import ai.skydive.agent.automation.ScreenVoice
import org.junit.Assert.*
import org.junit.Test
import ai.skydive.agent.automation.VisibleVoiceTap
import ai.skydive.agent.automation.WhatsAppGroup
import ai.skydive.agent.automation.WhatsAppSuffix

class ScreenVoiceTest {
    @Test fun voiceSelectsVisibleTextAcrossApps() {
        for(pkg in listOf("org.telegram.messenger","com.whatsapp","com.android.chrome","com.google.android.youtube")) {
            for(s in listOf("NOVA channel hai, wahan par click karo","नोवा चैनल है वहाँ पर क्लिक करो"))
                assertEquals(s,ScreenVoice.Tap(s.substringBefore(" ").lowercase()),ScreenVoice.parse(s,pkg))
            // Direct plain phrases without "wahan"/"uske" MUST also parse cleanly & match titles!
            assertEquals(ScreenVoice.Tap("nova"), ScreenVoice.parse("NOVA channel pe click karo", pkg))
            assertEquals(ScreenVoice.Tap("nova"), ScreenVoice.parse("NOVA channel open karo", pkg))
            assertEquals(ScreenVoice.Tap("message book"), ScreenVoice.parse("message book karke click kar do", pkg))
            val title=btn("a","Guardian NOVA",clickable=false)
            assertEquals(listOf(title),VisibleVoiceTap.targets(tree(title,pkg=pkg),"नोवा",true))
            assertEquals(listOf(title),VisibleVoiceTap.targets(tree(title,pkg=pkg),"nova",true))
            val noise=btn("b","NOVA",resId="id/message_text")
            assertEquals(listOf(title),VisibleVoiceTap.targets(tree(title,noise,pkg=pkg),"N O V A",true))
            val next=title.copy(id="next",topPx=650,bottomPx=750,label="NOVA Updates")
            assertEquals(2,VisibleVoiceTap.targets(tree(title,next,pkg=pkg),"nova",true).size)
            assertTrue(VisibleVoiceTap.targets(tree(title,pkg=pkg),"no",true).isEmpty())
            assertEquals(listOf(title),VisibleVoiceTap.targets(tree(title,pkg=pkg),"Guardian NOVA",false))
        }
        assertNull(VisibleVoiceTap.spokenName("NOVA channel hai wahan par click mat karo"))
        assertNull(VisibleVoiceTap.spokenName("message book karke click mat karo"))
        // Row-role detection ensures WhatsApp/Telegram/channel commands use primary-title + OCR fallback!
        assertTrue(VisibleVoiceTap.hasRowRole("NOVA channel"))
        assertFalse(VisibleVoiceTap.hasRowRole("Settings"))
    }
    @Test fun whatsAppPhoneEnding() {
        val pkg="com.whatsapp"
        for(s in listOf("jo 81 last mein number hai, uske upar click karo","जो ८१ लास्ट में नंबर है उसके ऊपर क्लिक करो",
            "click the number ending in 81","81 pe click karo","open chat ending in eighty one","इक्यासी वाले नंबर पर क्लिक करो"))
            assertEquals(s,ScreenVoice.PhoneEnding("81"),ScreenVoice.parse(s,pkg))
        for(s in listOf("81 pe click mat karo","send 81 to Papa","click number 81 and send","tap 25 80"))
            assertFalse(s,ScreenVoice.parse(s,pkg) is ScreenVoice.PhoneEnding)
        assertFalse(ScreenVoice.parse("81 pe click karo","com.android.chrome") is ScreenVoice.PhoneEnding)
        assertEquals(ScreenVoice.PhoneEnding("42"),ScreenVoice.parse("open the number ending in forty two",pkg))
        assertEquals(ScreenVoice.PhoneEnding("08"),ScreenVoice.parse("zero eight wale number par click kar do",pkg))
        assertEquals(ScreenVoice.PhoneEnding("281"),ScreenVoice.parse("open chat ending in two eight one",pkg))
        assertEquals(ScreenVoice.Numbers(3),ScreenVoice.parse("tap number 3",pkg))
        val row=btn("row","+91 98765 43281, new message").copy(leftPx=0,rightPx=1080,bottomPx=620)
        val title=btn("title","+91 98765 43281",resId="com.whatsapp:id/conversations_row_contact_name",clickable=false)
        val preview=btn("preview","+91 98765 43281",resId="com.whatsapp:id/message_text")
        val other=row.copy(id="b",label="+977 9812345681",topPx=650,bottomPx=875)
        assertEquals(listOf(title),WhatsAppSuffix.matches(tree(row,title,preview,pkg=pkg),"81"))
        assertEquals(2,WhatsAppSuffix.matches(tree(row,other,pkg=pkg),"81").size)
        assertEquals(listOf(row),WhatsAppSuffix.matches(tree(row,other,pkg=pkg),"281"))
        assertTrue(WhatsAppSuffix.matches(tree(preview,row.copy(label="Papa, +91 98765 43281"),pkg=pkg),"81").isEmpty())
        assertEquals("919876543281",WhatsAppSuffix.digits("+९१ ९८७६५-४३२८१"))
    }
    @Test fun spokenPositions() {
        val pkg="com.android.chrome"
        assertEquals(ScreenVoice.Location(50,50),ScreenVoice.parse("tap center",pkg))
        assertEquals(ScreenVoice.Location(25,80),ScreenVoice.parse("click at 25 percent, 80 percent",pkg))
        assertEquals(ScreenVoice.Location(90,10),ScreenVoice.parse("tap 90 10",pkg))
        assertNull(ScreenVoice.parse("tap 105 5",pkg))
        assertFalse(ScreenVoice.parse("don't click center",pkg) is ScreenVoice.Location)
    }
    @Test fun handsFreeWhatsApp() {
        val pkg="com.whatsapp"
        assertEquals(ScreenVoice.OpenWhatsApp,ScreenVoice.parse("WhatsApp pe click karo","com.android.chrome"))
        assertEquals("Papa",ai.skydive.agent.voice.VoiceOrder.callTarget("Papa ko phone lagao"))
        assertEquals(WhatsAppGroup.Request("Guardian NOVA",""),WhatsAppGroup.parse("Guardian NOVA group ko open karo"))
        assertEquals(WhatsAppGroup.Request("Guardian NOVA","kuch crazy aane wala hai"),
            WhatsAppGroup.parse("Guardian NOVA group mein kuch crazy aane wala hai message send kar do"))
        assertNull(WhatsAppGroup.parse("Guardian NOVA group mein mat bhej do"))
        val title=btn("title","Guardian NOVA")
        val entry=btn("e","",resId="com.whatsapp:id/entry",editable=true).copy(topPx=1800,bottomPx=1950)
        val members=btn("m","12 members")
        assertNull(WhatsAppGroup.composer(tree(title,entry,pkg=pkg),pkg,"Guardian NOVA"))
        assertNotNull(WhatsAppGroup.composer(tree(title,members,entry,pkg=pkg),pkg,"Guardian NOVA"))
        assertNull(WhatsAppGroup.composer(tree(title,members,entry,pkg=pkg),pkg,"Guardian"))
    }
    @Test fun voiceBadgeSelection() {
        val pkg = "com.android.chrome"
        for (s in listOf("show numbers","नंबर दिखाओ","numbers dikhao"))
            assertEquals(s,ScreenVoice.Numbers(null),ScreenVoice.parse(s,pkg))
        for (s in listOf("tap number three","click number 3","number teen pe click karo","नंबर ३ पर क्लिक करो"))
            assertEquals(s,ScreenVoice.Numbers(3),ScreenVoice.parse(s,pkg))
        for (s in listOf("tap number 49","tap number 0","don't click number 3","click number 3 and send","click 3"))
            assertFalse(s,ScreenVoice.parse(s,pkg) is ScreenVoice.Numbers)
    }
    @Test fun directCursorCommands() {
        val chrome = "com.android.chrome"
        for (s in listOf("click","tap here","yahan par click karo","यहाँ पर क्लिक करो","click at cursor"))
            assertEquals(s,ScreenVoice.Point,ScreenVoice.parse(s,chrome))
        assertEquals(ScreenVoice.MarkedPoint,ScreenVoice.parse("click the marked point",chrome))
        assertNotEquals(ScreenVoice.Point,ScreenVoice.parse("click search",chrome))
        assertNotEquals(ScreenVoice.Point,ScreenVoice.parse("don't click here",chrome))
    }
    @Test fun possessiveChatTab() {
        for (phrase in listOf("mere chat pe click karo","मेरे चैट पर क्लिक करो","tap my chats")) {
            assertEquals(phrase, ScreenVoice.Tap("chats"), ScreenVoice.parse(phrase,"org.telegram.messenger"))
        }
        assertNotEquals(ScreenVoice.Tap("chats"), ScreenVoice.parse("Ravi chat pe click karo","org.telegram.messenger"))
    }

    private fun btn(
        id: String,
        label: String,
        hint: String = "",
        resId: String = "",
        clickable: Boolean = true,
        editable: Boolean = false,
        password: Boolean = false,
        scrollable: Boolean = false
    ) = UiNodeSnapshot(
        id = id,
        label = label,
        hint = hint,
        className = "Button",
        viewIdResourceName = resId,
        leftPx = 100,
        topPx = 400,
        rightPx = 400,
        bottomPx = 520,
        normCenterX = 0.25f,
        normCenterY = 0.2f,
        clickable = clickable,
        editable = editable,
        scrollable = scrollable,
        checked = false,
        focused = false,
        password = password
    )

    private fun tree(vararg nodes: UiNodeSnapshot, pkg: String = "com.android.settings") =
        UiTreeSnapshot(1L, pkg, 1080, 2400, 0L, nodes.toList())

    @Test fun parsesCoreTapTypePasteInspectAndMarkCommands() {
        assertEquals(ScreenVoice.Mark, ScreenVoice.parse("अभी मैं क्या highlight कर रहा हूँ", "com.android.settings"))
        assertEquals(ScreenVoice.Inspect, ScreenVoice.parse("What's on my screen?", "com.android.settings"))
        assertEquals(ScreenVoice.Inspect, ScreenVoice.parse("स्क्रीन पर क्या है", "com.android.settings"))
        assertEquals(ScreenVoice.Paste, ScreenVoice.parse("paste kar do", "com.whatsapp"))
        assertEquals(ScreenVoice.Paste, ScreenVoice.parse("paste karo", "com.whatsapp"))
        assertEquals(ScreenVoice.Paste, ScreenVoice.parse("पेस्ट करो", "com.whatsapp"))
        assertEquals(ScreenVoice.Type("Hello World!"), ScreenVoice.parse("type Hello World!", "com.whatsapp"))
        assertEquals(ScreenVoice.Type("namaste"), ScreenVoice.parse("type karo: namaste", "com.whatsapp"))
        assertEquals(ScreenVoice.Tap("settings"), ScreenVoice.parse("click on Settings", "com.android.launcher3"))
        assertEquals(ScreenVoice.Tap("settings"), ScreenVoice.parse("open settings", "com.android.launcher3"))
        assertEquals(ScreenVoice.Tap("about"), ScreenVoice.parse("tap the About button", "com.android.settings"))
        assertEquals(ScreenVoice.Tap("0"), ScreenVoice.parse("click on 0", "com.google.android.dialer"))
        assertEquals(ScreenVoice.Tap("ज़ीरो"), ScreenVoice.parse("ज़ीरो पर टैप करो", "com.google.android.dialer"))
        assertEquals(ScreenVoice.Tap("paste"), ScreenVoice.parse("click paste", "com.whatsapp"))
        assertEquals(
            ScreenVoice.Prompt(PromptHandoff.Request("create a subscribe button image", send = true)),
            ScreenVoice.parse("open ChatGPT and give a prompt to create a subscribe button image", "com.android.launcher3")
        )
    }

    @Test fun rejectsSendCompoundNegativeAndAmbiguousReels() {
        assertNull(ScreenVoice.parse("click send", "com.whatsapp"))
        assertNull(ScreenVoice.parse("click on the send button", "com.whatsapp"))
        assertNull(ScreenVoice.parse("click भेजें", "com.whatsapp"))
        assertNull(ScreenVoice.parse("don't click settings", "com.android.settings"))
        assertNull(ScreenVoice.parse("click settings and then about", "com.android.settings"))
        assertNull(ScreenVoice.parse("type hello and send", "com.whatsapp"))
        assertNull(ScreenVoice.parse("click it", "com.android.settings"))
        assertNull(ScreenVoice.parse("", "com.android.settings"))
        assertEquals(ScreenVoice.Unclear, ScreenVoice.parse("click my reels", "com.instagram.android"))
    }

    @Test fun matchesAliasesCaseInsensitivelyAndSkipsPasswordOrEditable() {
        val zero = btn("#1", "0")
        val settings = btn("#2", "Settings")
        val about = btn("#3", "About")
        val paste = btn("#4", "Paste")
        val pwd = btn("#5", "0", password = true)
        val edit = btn("#6", "Settings", editable = true)
        val t = tree(zero, settings, about, paste, pwd, edit)

        assertEquals(listOf(zero), ScreenVoice.matches(t, "zero"))
        assertEquals(listOf(zero), ScreenVoice.matches(t, "ज़ीरो"))
        assertEquals(listOf(zero), ScreenVoice.matches(t, "०"))
        assertEquals(listOf(settings), ScreenVoice.matches(t, "Settings"))
        assertEquals(listOf(settings), ScreenVoice.matches(t, "सेटिंग्स"))
        assertEquals(listOf(about), ScreenVoice.matches(t, "अबाउट"))
        assertEquals(listOf(paste), ScreenVoice.matches(t, "पेस्ट"))
        assertTrue(ScreenVoice.matches(t, "delete").isEmpty())
    }

    @Test fun mixedScriptNavigation() {
        val ig = "com.instagram.android"
        val tg = "org.telegram.messenger"
        val reels = ScreenVoice.Instagram(ai.skydive.agent.automation.InstagramVoice.Action.REELS)
        assertEquals(reels,ScreenVoice.parse("read पे click करो",ig))
        assertEquals(ScreenVoice.Launch(true,reels),ScreenVoice.parse("Instagram open करके reel option को click करो",tg))
        val channel = ScreenVoice.Tap("encrypted")
        assertEquals(ScreenVoice.Launch(false,channel),ScreenVoice.parse("Telegram open करके जो encrypted का chat है उस पर click करो",ig))
        assertEquals(ScreenVoice.Launch(true,channel,true),ScreenVoice.parse("Instagram open करके encrypted channel को open करो",tg))
        assertEquals(channel,ScreenVoice.parse("click on Encrypted channel",tg))
        assertEquals(channel,ScreenVoice.parse("Encrypted वाली chat पर click करो",tg))
        assertEquals(channel,ScreenVoice.parse("chat पर click करो Encrypted",tg))
        assertEquals(ScreenVoice.Tap("profile"),ScreenVoice.parse("Jarvis, profile पर click करो",tg))
        assertEquals(ScreenVoice.Point,ScreenVoice.parse("यहाँ click करो",ig))
        assertEquals(ScreenVoice.Scroll("down"),ScreenVoice.parse("scroll करो",ig))
        assertEquals(ScreenVoice.Tap("browser"),ScreenVoice.parse("नीचे bottom में browser पर click करो",tg))
        assertEquals(ScreenVoice.Tap("termux"),ScreenVoice.parse("Termux पर click करो",tg))
        assertNull(ScreenVoice.parse("Telegram open करके encrypted channel पर click मत करो",ig))
    }

    @Test fun rowTitleNotSnippet() {
        val row = btn("#1","Channel, Encrypted, latest post").copy(rightPx=1000)
        val other = row.copy(id="#2",label="News, Encrypted",topPx=540,bottomPx=640)
        val tg = "org.telegram.messenger"
        assertEquals(listOf(row),ScreenVoice.matches(tree(row,other,pkg=tg),"encrypted"))
        assertEquals(2,ScreenVoice.matches(tree(row,other.copy(label="Encrypted, another"),pkg=tg),"encrypted").size)
    }
}
