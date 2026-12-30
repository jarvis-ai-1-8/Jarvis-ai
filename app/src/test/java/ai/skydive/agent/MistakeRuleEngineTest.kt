package ai.skydive.agent
import org.junit.Assert.assertNull

import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.automation.MistakeRuleEngine
import ai.skydive.agent.automation.SemanticNodeScorer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MistakeRuleEngineTest {

    private class MemoryRuleStorage : MistakeRuleEngine.RuleStorage {
        var data: String? = null
        override fun read(): String? = data
        override fun write(value: String) {
            data = value
        }
    }

    private lateinit var store: MemoryRuleStorage

    @Before
    fun setup() {
        store = MemoryRuleStorage()
        MistakeRuleEngine.clearForTest(store)
    }

    @After
    fun teardown() {
        MistakeRuleEngine.clearForTest(null)
    }

    private fun node(
        id: String,
        label: String,
        resId: String,
        xNorm: Float,
        yNorm: Float
    ) = UiNodeSnapshot(
        id = id,
        label = label,
        hint = "",
        className = "FrameLayout",
        viewIdResourceName = resId,
        leftPx = (xNorm * 1080f).toInt() - 40,
        topPx = (yNorm * 2400f).toInt() - 40,
        rightPx = (xNorm * 1080f).toInt() + 40,
        bottomPx = (yNorm * 2400f).toInt() + 40,
        normCenterX = xNorm,
        normCenterY = yNorm,
        clickable = true,
        editable = false,
        scrollable = false,
        checked = false,
        focused = false,
        password = false
    )

    @Test
    fun contrastiveCorrectionPersistsVetoesWrongNodeAndRedirectsGoal() {
        val pkg = "com.example.shopapp"
        val wrongPromo = node("#P1", "Shop", "$pkg:id/wrong_promo_tab", 0.50f, 0.94f)
        val accountTab = node("#P2", "Account", "$pkg:id/account_tab", 0.88f, 0.94f)

        MistakeRuleEngine.recordUiAction(
            appPkg = pkg,
            toolName = "tap",
            userGoal = "open profile",
            nodeId = "#P1",
            resolvedLabel = "Shop",
            shortResId = "wrong_promo_tab",
            xNorm = 0.50f,
            yNorm = 0.94f,
            preDigestHash = "abc",
            preClickSeq = 1L,
            nowMs = 1_000L
        )
        val learned = MistakeRuleEngine.detectAndLearnCorrection(
            "नहीं, shop नहीं account_tab खोलो, ये गलती मत करो",
            activeAppPkg = pkg,
            nowMs = 5_000L
        )
        assertNotNull(learned)
        assertEquals("shop", learned!!.forbiddenLabel)
        assertEquals("account_tab", learned.preferredTarget)
        assertNotNull(store.data)

        // Simulate app restart reload from SharedPreferences
        MistakeRuleEngine.initWithStorage(store)

        val wrongScore = SemanticNodeScorer.scoreSemanticMatchForApp(pkg, "shop", wrongPromo, 2400)
        assertTrue("Expected #wrong_promo_tab <= -500, got $wrongScore", wrongScore <= -500)

        val redirected = SemanticNodeScorer.resolveEffectiveQuery(pkg, "open profile")
        assertEquals("account_tab", redirected)

        val rightScore = SemanticNodeScorer.scoreSemanticMatchForApp(pkg, redirected, accountTab, 2400)
        assertTrue("Expected #account_tab >= 220, got $rightScore", rightScore >= 220)

        val picked = SemanticNodeScorer.findBestSemanticNode("open profile", listOf(wrongPromo, accountTab), 2400, pkg)
        assertEquals(accountTab, picked)
    }

    @Test
    fun directMistakeVetoVetoesLastActionAcrossReload() {
        val pkg = "com.example.news"
        val badBanner = node("#P9", "Promo", "$pkg:id/bad_banner", 0.50f, 0.20f)
        MistakeRuleEngine.recordUiAction(
            appPkg = pkg,
            toolName = "tap",
            userGoal = "close popup",
            nodeId = "#P9",
            resolvedLabel = "Promo",
            shortResId = "bad_banner",
            xNorm = 0.50f,
            yNorm = 0.20f,
            preDigestHash = "def",
            preClickSeq = 2L,
            nowMs = 2_000L
        )
        val rule = MistakeRuleEngine.detectAndLearnCorrection("यह mistake दोबारा मत करना", pkg, nowMs = 8_000L)
        assertNotNull(rule)

        // Simulate reload from disk
        MistakeRuleEngine.initWithStorage(store)

        val score = SemanticNodeScorer.scoreSemanticMatchForApp(pkg, "Promo", badBanner, 2400)
        assertTrue("Expected #bad_banner <= -500 across reload, got $score", score <= -500)
    }

    @Test
    fun deadNoOpTapPenalizesWrapperNodeTemporarily() {
        val pkg = "com.instagram.android"
        val wrapper = node("#P5", "Reels", "$pkg:id/clips_tab", 0.60f, 0.94f)
        val penalties = HashMap<String, Long>()
        val added = MistakeRuleEngine.penalizeIfNoOp(
            appPkg = pkg,
            node = wrapper,
            preDigestHash = "samehash",
            postDigestHash = "samehash",
            preClickSeq = 10L,
            postClickSeq = 10L,
            penalties = penalties,
            nowMs = 1_000L
        )
        assertTrue(added)
        assertEquals(13_000L, penalties[SemanticNodeScorer.deadNodeKey(pkg, wrapper)])
    }

    @Test
    fun shortTokenVetoUsesWordBoundariesAndMalformedRuleEntryIsSkipped() {
        val pkg = "com.example.safe"
        store.data = """[
            {"bad_entry": 123},
            {"app_package":"$pkg","user_goal":"*","forbidden_res_id":"","forbidden_label":"ad","preferred_target":"","rule_summary":"Skip ad"}
        ]"""
        MistakeRuleEngine.initWithStorage(store)
        val adBtn = node("#P1", "Ad", "$pkg:id/promo", 0.5f, 0.3f)
        val addressBtn = node("#P2", "Address", "$pkg:id/shipping_addr", 0.5f, 0.5f)
        val downloadBtn = node("#P3", "Download", "$pkg:id/dl_btn", 0.5f, 0.7f)
        assertTrue(MistakeRuleEngine.scoreAdjustment(pkg, "ad", adBtn) <= -500)
        assertEquals(0, MistakeRuleEngine.scoreAdjustment(pkg, "address", addressBtn))
        assertEquals(0, MistakeRuleEngine.scoreAdjustment(pkg, "download", downloadBtn))
    }

    @Test fun oneWrongOptionPersistsWithoutExecutingTheReplacement() {
        val pkg = "com.example.reader"
        MistakeRuleEngine.recordUiAction(pkg,"tap","search","#P7","Share","share_icon",.7f,.5f,"",2L,1000L)
        assertNull(MistakeRuleEngine.detectAndLearnCorrection("Type wrong option",pkg,2000L))
        assertNull(MistakeRuleEngine.detectAndLearnCorrection("wrong option","com.other",2000L))
        val rule = MistakeRuleEngine.detectAndLearnCorrection("Wrong option, I meant Search",pkg,2000L)
        assertEquals("search", rule?.preferredTarget)
        MistakeRuleEngine.initWithStorage(store)
        val share = node("#P23","Share","$pkg:id/share_icon",.2f,.8f)
        assertTrue(MistakeRuleEngine.scoreAdjustment(pkg,"search",share) <= -500)
        assertEquals(0, MistakeRuleEngine.scoreAdjustment("com.other","search",share))
        assertNull(MistakeRuleEngine.redirectQuery(pkg,"share"))
    }
}
