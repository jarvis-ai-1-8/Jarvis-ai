package ai.skydive.agent

import ai.skydive.agent.accessibility.ScreenReliability
import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.automation.TapTarget
import ai.skydive.agent.automation.TargetIds
import org.junit.Assert.*
import org.junit.Test

class ScreenClickFixTest {
    private fun node(
        id: String,
        label: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        clickable: Boolean = true,
        resId: String = "",
        password: Boolean = false,
        scrollable: Boolean = false,
        editable: Boolean = false,
        hint: String = ""
    ) = UiNodeSnapshot(
        id = id,
        label = label,
        hint = hint,
        className = if (clickable) "ViewGroup" else "TextView",
        viewIdResourceName = resId,
        leftPx = left,
        topPx = top,
        rightPx = right,
        bottomPx = bottom,
        normCenterX = (left + right) / 2f / 1080f,
        normCenterY = (top + bottom) / 2f / 2400f,
        clickable = clickable,
        editable = editable,
        scrollable = scrollable,
        checked = false,
        focused = false,
        password = password
    )

    @Test
    fun namedResolvesNonClickableLabelInsideClickableCard() {
        val card = node("#P1", "", 40, 800, 340, 1080, clickable = true)
        val label = node("#P2", "Documents", 80, 920, 300, 980, clickable = false)
        val count = node("#P3", "215", 130, 990, 250, 1030, clickable = false)
        val hits = TapTarget.named(listOf(card, label, count), "Documents")
        assertEquals(listOf(card), hits)
    }

    @Test
    fun agreesAndNamedHandleNumericCountBadgesWithoutWeakeningSafety() {
        val docsNewline = node("#P1", "Documents\n215", 40, 800, 340, 1080, clickable = true)
        val docsComma = node("#P2", "Documents, 215 items", 40, 800, 340, 1080, clickable = true)
        val docsCountOnly = node("#P3", "215", 40, 800, 340, 1080, clickable = true, resId = "com.coloros.filemanager:id/documents")
        val sendMoney = node("#P4", "Send money", 40, 800, 340, 1080, clickable = true)
        val searchHistory = node("#P5", "Search history", 40, 800, 340, 1080, clickable = true)
        val blankIcon = node("#P6", "", 40, 800, 140, 900, clickable = true)

        assertTrue(TapTarget.agrees(docsNewline, "Documents"))
        assertTrue(TapTarget.agrees(docsComma, "Documents"))
        assertTrue(TapTarget.agrees(docsCountOnly, "Documents"))
        assertFalse(TapTarget.agrees(blankIcon, ""))
        assertTrue(TapTarget.agrees(blankIcon, "#P6"))
        assertFalse(TapTarget.agrees(sendMoney, "Send"))
        assertFalse(TapTarget.agrees(searchHistory, "Search"))
        assertEquals(listOf(docsNewline), TapTarget.named(listOf(docsNewline), "Documents"))
        assertEquals(listOf(docsComma), TapTarget.named(listOf(docsComma), "Documents"))
    }

    @Test
    fun atResolvesNestedClickableWrappersAndNonClickableChildLabels() {
        val outer = node("#P1", "Documents", 20, 780, 360, 1100, clickable = true)
        val inner = node("#P2", "Documents", 60, 820, 320, 1060, clickable = true)
        assertEquals(inner, TapTarget.at(listOf(outer, inner), 180f, 940f, "Documents"))

        val card = node("#P3", "", 40, 800, 340, 1080, clickable = true)
        val text = node("#P4", "Documents", 80, 920, 300, 980, clickable = false)
        assertEquals(card, TapTarget.at(listOf(card, text), 180f, 950f, "Documents"))

        // Password fields still hard-block coordinate taps
        val pwd = node("#P5", "", 40, 800, 340, 1080, clickable = true, password = true)
        assertNull(TapTarget.at(listOf(outer, pwd), 180f, 940f, "Documents"))

        // Sibling overlapping non-nested controls remain safely ambiguous
        val left = node("#P6", "OK", 100, 900, 260, 1000, clickable = true)
        val right = node("#P7", "OK", 180, 900, 340, 1000, clickable = true)
        assertNull(TapTarget.at(listOf(left, right), 220f, 950f, "OK"))
    }

    @Test
    fun targetIdsSurviveSmallerIntermediateScans() {
        val ids = TargetIds()
        val a = node("", "Home", 0, 2200, 200, 2350)
        val b = node("", "Documents", 40, 800, 340, 1080)
        val first = ids.assign("com.coloros.filemanager", listOf(a, b))
        val smallScan = ids.assign("com.coloros.filemanager", listOf(a))
        val fullAgain = ids.assign("com.coloros.filemanager", listOf(a, b))
        assertEquals(first[0].id, smallScan[0].id)
        assertEquals(first[1].id, fullAgain[1].id)
    }

    @Test
    fun safeNavigationIncludesReadOnlyCategoriesButRejectsActions() {
        assertTrue(ScreenReliability.safeNavigation("Documents\n215", ""))
        assertTrue(ScreenReliability.safeNavigation("Documents, 215 items", ""))
        assertTrue(ScreenReliability.safeNavigation("Photos", ""))
        assertTrue(ScreenReliability.safeNavigation("Downloads", ""))
        assertFalse(ScreenReliability.safeNavigation("Send", "id/send"))
        assertFalse(ScreenReliability.safeNavigation("Delete", "id/delete"))
        assertFalse(ScreenReliability.safeNavigation("Pay now", "id/pay"))
    }
}
