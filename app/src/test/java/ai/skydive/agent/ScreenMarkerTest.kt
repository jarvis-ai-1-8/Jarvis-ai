package ai.skydive.agent

import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.accessibility.UiTreeSnapshot
import ai.skydive.agent.overlay.ScreenMarker
import org.junit.Assert.*
import org.junit.Test

class ScreenMarkerTest {
    private val row = UiNodeSnapshot("#1","Settings","","View","settings",0,100,600,200,.5f,.2f,
        true,false,false,false,false,false)
    private val label = row.copy(id="#2", label="About", clickable=false, leftPx=40, rightPx=180)
    private fun pick(vararg nodes: UiNodeSnapshot) = ScreenMarker.pick(
        UiTreeSnapshot(1,"dev.test",600,1200,0,nodes.toList()),80f,150f)

    @Test fun selectsOnlyTheMarkedLabel() {
        assertEquals(label,pick(row,label))
        assertEquals(row,pick(row,label.copy(leftPx=82)))
        assertNull(pick(label.copy(leftPx=82)))
        assertNull(pick(label,label.copy(label="Delete")))
        assertNull(pick(row,label.copy(password=true)))
        assertNull(pick(row,label.copy(editable=true)))
        // Unlabelled images and scrollable containers must never produce a hallucinated label.
        assertNull(pick(row.copy(label="", className="ImageView")))
        assertNull(pick(row.copy(scrollable=true)))
        // Out-of-bounds or NaN coordinates must be rejected.
        assertNull(ScreenMarker.pick(UiTreeSnapshot(1,"dev.test",600,1200,0,listOf(row)), -1f, 150f))
        assertNull(ScreenMarker.pick(UiTreeSnapshot(1,"dev.test",600,1200,0,listOf(row)), Float.NaN, 150f))
        assertNull(ScreenMarker.pick(UiTreeSnapshot(1,"dev.test",600,1200,0,listOf(row)), 600f, 150f))
        // Identical nested labels collapse to the innermost element.
        val sameInner = row.copy(id="#3", clickable=false, leftPx=40, rightPx=180)
        assertEquals(sameInner, pick(row, sameInner))
    }

    @Test fun recognisesQuestionsWithoutInterceptingOtherCommands() {
        listOf("What am I highlighting?", "What did I highlight?", "What have I marked?",
            "अभी मैं क्या highlight कर रहा हूँ", "अभी मैं क्या हाइलाइट कर रहा हूं?",
            "अभी मैंने क्या हाइलाइट किया है?", "abhi main kya highlight kar raha hu",
            "अभी मैं क्या हाईलाइट कर रही हूँ", "abhi main kya mark kar rahi hoon",
            "please read the highlighted button right now", "What's marked?").forEach {
            assertTrue(it,ScreenMarker.question(it))
        }
        assertFalse(ScreenMarker.question("Highlight this button"))
        assertFalse(ScreenMarker.question("Type what did I highlight"))
        assertFalse(ScreenMarker.question("Click Settings"))
    }
}
