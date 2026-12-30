package ai.skydive.agent

import ai.skydive.agent.screen.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class UnifiedScreenEngineTest {

    @Before
    fun reset() {
        ScreenStateEngine.clear()
        ScreenDiagnosticLogger.clear()
    }

    private fun el(
        index: Int,
        text: String = "",
        desc: String = "",
        resId: String = "",
        left: Int = 0,
        top: Int = 0,
        right: Int = 300,
        bottom: Int = 180,
        clickable: Boolean = true,
        parentIdx: Int = -1,
        selected: Boolean = false,
        checked: Boolean = false,
        editable: Boolean = false,
        password: Boolean = false,
        scrollable: Boolean = false,
        cls: String = "View"
    ) = ScreenElement(
        index = index,
        id = "#E${index + 1}",
        text = text,
        contentDescription = desc,
        hint = "",
        resourceId = resId,
        className = cls,
        bounds = IntRect(left, top, right, bottom),
        parentClickableIndex = parentIdx,
        clickable = clickable,
        hasClickAction = clickable,
        editable = editable,
        enabled = true,
        selected = selected,
        checked = checked,
        scrollable = scrollable,
        password = password,
        visible = true
    )

    private fun snap(
        pkg: String = "com.coloros.filemanager",
        windowId: Int = 10,
        elements: List<ScreenElement>,
        rotation: Int = 0,
        hasPasswordFocused: Boolean = false,
        isProtected: Boolean = false
    ) = ScreenSnapshot(
        packageName = pkg,
        windowId = windowId,
        windowLayer = 1,
        generation = 1L,
        contentRevision = 1L,
        timestampMs = 1000L,
        screenWidth = 1080,
        screenHeight = 2400,
        rotation = rotation,
        windowBounds = IntRect(0, 0, 1080, 2400),
        elements = elements,
        hasPasswordFocused = hasPasswordFocused,
        isProtected = isProtected
    )

    @Test
    fun activeWindowResolverIgnoresOverlaysImeAndSelectsFocusedApp() {
        val own = ActiveWindowResolver.WindowCandidate(1, "ai.skydive.agent", ActiveWindowResolver.TYPE_APPLICATION, false, false, 99, IntRect(0, 0, 1080, 2400))
        val ime = ActiveWindowResolver.WindowCandidate(2, "com.google.android.inputmethod.latin", ActiveWindowResolver.TYPE_INPUT_METHOD, true, true, 90, IntRect(0, 1500, 1080, 2400))
        val bgApp = ActiveWindowResolver.WindowCandidate(3, "com.android.settings", ActiveWindowResolver.TYPE_APPLICATION, false, false, 1, IntRect(0, 0, 1080, 1200))
        val fgApp = ActiveWindowResolver.WindowCandidate(4, "com.coloros.filemanager", ActiveWindowResolver.TYPE_APPLICATION, true, true, 2, IntRect(0, 0, 1080, 2400))

        val decision = ActiveWindowResolver.selectActiveWindow(
            activeRoot = ime,
            windows = listOf(own, ime, bgApp, fgApp),
            ownPackage = "ai.skydive.agent",
            appInForeground = false,
            inPipMode = false,
            displayHeight = 2400
        )
        assertTrue(decision is ActiveWindowResolver.Decision.Selected)
        assertEquals("com.coloros.filemanager", (decision as ActiveWindowResolver.Decision.Selected).window.packageName)

        val perm = ActiveWindowResolver.WindowCandidate(5, "com.google.android.permissioncontroller", ActiveWindowResolver.TYPE_APPLICATION, true, true, 10, IntRect(0, 800, 1080, 1600))
        val blocked = ActiveWindowResolver.selectActiveWindow(perm, listOf(perm, fgApp), "ai.skydive.agent", false, false, 2400)
        assertTrue(blocked is ActiveWindowResolver.Decision.Blocked)
    }

    @Test
    fun coordinateMapperMapsScreenshotsAndRejectsRotationMismatch() {
        val pt = CoordinateMapper.screenshotPointToDisplay(
            shotX = 270f, shotY = 600f,
            shotWidth = 540, shotHeight = 1200,
            targetBounds = IntRect(0, 0, 1080, 2400),
            displayWidth = 1080, displayHeight = 2400
        )
        assertNotNull(pt)
        assertEquals(540f, pt!!.first, 0.5f)
        assertEquals(1200f, pt.second, 0.5f)

        // Landscape screenshot mapped to portrait window must be rejected
        assertNull(
            CoordinateMapper.screenshotPointToDisplay(
                shotX = 500f, shotY = 200f,
                shotWidth = 1200, shotHeight = 540,
                targetBounds = IntRect(0, 0, 1080, 2400),
                displayWidth = 1080, displayHeight = 2400
            )
        )
    }

    @Test
    fun screenStateEngineDistinguishesHarmlessFromMeaningfulChanges() {
        val base = snap(elements = listOf(
            el(0, "Documents", resId = "id/docs", left = 40, top = 800, right = 340, bottom = 1080),
            el(1, "Videos", resId = "id/videos", left = 370, top = 800, right = 670, bottom = 1080),
            el(2, "Audio", resId = "id/audio", left = 700, top = 800, right = 1000, bottom = 1080)
        ))
        val first = ScreenStateEngine.publish(base)
        // Badge count change on same screen is harmless (same generation)
        val badgeUpdate = base.copy(elements = listOf(
            el(0, "Documents 216", resId = "id/docs", left = 40, top = 800, right = 340, bottom = 1080),
            el(1, "Videos", resId = "id/videos", left = 370, top = 800, right = 670, bottom = 1080),
            el(2, "Audio", resId = "id/audio", left = 700, top = 800, right = 1000, bottom = 1080)
        ))
        val second = ScreenStateEngine.publish(badgeUpdate)
        assertEquals(first.generation, second.generation)
        assertTrue(second.contentRevision > first.contentRevision)

        // Package change bumps generation
        val switched = ScreenStateEngine.publish(base.copy(packageName = "com.instagram.android"))
        assertTrue(switched.generation > second.generation)
    }

    @Test
    fun targetResolverHandlesAliasesParentsSafetyAndBookTitles() {
        val card = el(0, "", left = 40, top = 800, right = 340, bottom = 1080, clickable = true)
        val label = el(1, "Documents", left = 80, top = 900, right = 300, bottom = 970, clickable = false, parentIdx = 0)
        val count = el(2, "215", left = 120, top = 980, right = 260, bottom = 1030, clickable = false, parentIdx = 0)
        val pdfFile = el(3, "Documents.pdf", left = 40, top = 1200, right = 900, bottom = 1320, clickable = true)
        val deleteBtn = el(4, "Delete Documents", left = 40, top = 1400, right = 500, bottom = 1520, clickable = true)
        val gridSnap = snap(elements = listOf(card, label, count, pdfFile, deleteBtn))

        val res = ScreenTargetResolver.resolve(gridSnap, "डॉक्यूमेंट", ScreenTargetResolver.TargetKind.CATEGORY_FOLDER)
        assertTrue("Expected Found, got $res", res is ScreenTargetResolver.Resolution.Found)
        assertEquals(card, (res as ScreenTargetResolver.Resolution.Found).target.actionElement)

        // Entrepreneur spoken book title matches underscored filename
        val bookRow = el(0, "The_Entrepreneur_Mind_100_Essential_Beliefs_Characteristics.pdf", left = 40, top = 400, right = 1020, bottom = 540, clickable = true)
        val otherBook = el(1, "Atomic_Habits_Summary.pdf", left = 40, top = 560, right = 1020, bottom = 700, clickable = true)
        val bookRes = ScreenTargetResolver.resolve(
            snap(elements = listOf(bookRow, otherBook)),
            "Entrepreneur wali book",
            ScreenTargetResolver.TargetKind.DOCUMENT_FILE
        )
        assertTrue("Expected book Found, got $bookRes", bookRes is ScreenTargetResolver.Resolution.Found)
        assertEquals(bookRow, (bookRes as ScreenTargetResolver.Resolution.Found).target.actionElement)

        // Reels never picks Profile
        val profile = el(0, "Profile", resId = "id/profile_tab", left = 840, top = 2150, right = 1040, bottom = 2350, clickable = true)
        val reels = el(1, "Reels", resId = "id/clips_tab", left = 440, top = 2150, right = 640, bottom = 2350, clickable = true)
        val igRes = ScreenTargetResolver.resolve(
            snap(pkg = "com.instagram.android", elements = listOf(profile, reels)),
            "रील",
            ScreenTargetResolver.TargetKind.NAVIGATION_TAB
        )
        assertTrue(igRes is ScreenTargetResolver.Resolution.Found)
        assertEquals(reels, (igRes as ScreenTargetResolver.Resolution.Found).target.actionElement)

        // Ambiguous duplicate controls never guess
        val ok1 = el(0, "OK", left = 100, top = 900, right = 400, bottom = 1020, clickable = true)
        val ok2 = el(1, "OK", left = 500, top = 900, right = 800, bottom = 1020, clickable = true)
        val amb = ScreenTargetResolver.resolve(snap(elements = listOf(ok1, ok2)), "OK")
        assertTrue(amb is ScreenTargetResolver.Resolution.Ambiguous)
    }

    @Test
    fun actionVerifierEnforcesEvidenceBasedPostconditions() {
        val grid = snap(elements = listOf(
            el(0, "Photos", left = 40, top = 500, right = 340, bottom = 700),
            el(1, "Videos", left = 370, top = 500, right = 670, bottom = 700),
            el(2, "Documents", left = 700, top = 500, right = 1000, bottom = 700)
        ))
        assertFalse(ActionVerifier.verifyFolderOpen(grid, grid, "Documents").verified)

        val opened = snap(elements = listOf(
            el(0, "Back", resId = "id/up", left = 20, top = 120, right = 120, bottom = 220),
            el(1, "Documents", resId = "id/toolbar_title", left = 160, top = 120, right = 600, bottom = 220, clickable = false)
        ))
        assertTrue(ActionVerifier.verifyFolderOpen(grid, opened, "Documents").verified)

        val profileScreen = snap(pkg = "com.instagram.android", elements = listOf(
            el(0, "100 posts", left = 200, top = 400, right = 400, bottom = 460),
            el(1, "500 followers", left = 420, top = 400, right = 660, bottom = 460)
        ))
        assertEquals(ActionPhase.FAILED, ActionVerifier.verifyReelsOpen(profileScreen).phase)

        val reelsScreen = snap(pkg = "com.instagram.android", elements = listOf(
            el(0, "Reels", resId = "id/clips_tab", left = 440, top = 2150, right = 640, bottom = 2350, selected = true)
        ))
        assertTrue(ActionVerifier.verifyReelsOpen(reelsScreen).verified)

        val loggerEntry = ScreenDiagnosticLogger.record(ActionPhase.FAILED, "com.coloros.filemanager", 10, "Documents", reason = "gesture_cancelled")
        assertEquals(loggerEntry, ScreenDiagnosticLogger.lastFailure())
        assertTrue(loggerEntry.format().contains("gesture_cancelled"))
    }
}
