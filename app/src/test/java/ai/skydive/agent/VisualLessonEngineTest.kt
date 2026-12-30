package ai.skydive.agent

import ai.skydive.agent.education.LessonKind
import ai.skydive.agent.education.VisualLessonEngine
import ai.skydive.agent.education.VisualLessonState
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualLessonEngineTest {

    @After
    fun cleanup() {
        VisualLessonState.dismiss()
    }

    @Test
    fun matchesAppleToZebraAlphabetDeck() {
        val lesson = VisualLessonEngine.matchLocalLesson("teach my small brother apple to zebra in card style")
        assertNotNull(lesson)
        assertEquals(LessonKind.FLASHCARDS, lesson!!.kind)
        assertEquals(26, lesson.cards.size)
        assertEquals("A", lesson.cards.first().badge)
        assertEquals("Apple", lesson.cards.first().title)
        assertEquals("Z", lesson.cards.last().badge)
        assertEquals("Zebra", lesson.cards.last().title)
    }

    @Test
    fun matchesOneToHundredCountingGridAndWords() {
        val lesson = VisualLessonEngine.matchLocalLesson("1 se 100 ginti dikhao in card style")
        assertNotNull(lesson)
        assertEquals(LessonKind.NUMBER_GRID, lesson!!.kind)
        assertEquals(100, lesson.cards.size)
        assertEquals("One", VisualLessonEngine.numberToWords(1))
        assertEquals("Forty-Two", VisualLessonEngine.numberToWords(42))
        assertEquals("One Hundred", VisualLessonEngine.numberToWords(100))
    }

    @Test
    fun matchesTablesColorsShapesAndSolarSystem() {
        val table = VisualLessonEngine.matchLocalLesson("teach 7 ka pahada")
        assertNotNull(table)
        assertEquals(LessonKind.TABLE, table!!.kind)
        assertEquals("7 × 10", table.cards.last().badge)
        assertEquals("70", table.cards.last().title)

        assertEquals(7, VisualLessonEngine.matchLocalLesson("teach colors as cards")!!.cards.size)
        assertEquals(6, VisualLessonEngine.matchLocalLesson("show shapes as cards")!!.cards.size)
        assertEquals(9, VisualLessonEngine.matchLocalLesson("explain solar system in card style")!!.cards.size)
    }

    @Test
    fun buildsCustomAiLessonFromToolJsonAndNavigates() {
        val args = buildJsonObject {
            put("title", "How Plants Eat (Photosynthesis)")
            put("kind", "STEPS")
            put("cards", buildJsonArray {
                add(buildJsonObject {
                    put("badge", "1")
                    put("title", "Sunlight")
                    put("subtitle", "Leaves catch warm sunlight")
                    put("emoji", "☀️")
                })
                add(buildJsonObject {
                    put("badge", "2")
                    put("title", "Water")
                    put("subtitle", "Roots drink water from soil")
                    put("emoji", "💧")
                })
            })
        }
        val lesson = VisualLessonEngine.fromToolArgs(args)
        assertEquals(LessonKind.STEPS, lesson.kind)
        assertEquals(2, lesson.cards.size)
        VisualLessonState.show(lesson)
        assertEquals("Sunlight", VisualLessonState.lesson.value?.activeCard?.title)
        VisualLessonState.step(1)
        assertEquals("Water", VisualLessonState.lesson.value?.activeCard?.title)
        VisualLessonState.jumpToLabel("Sunlight")
        assertEquals(0, VisualLessonState.lesson.value?.activeIndex)
        VisualLessonState.dismiss()
        assertNull(VisualLessonState.lesson.value)
    }

    @Test
    fun visualOnlyRequestsCannotOpenAnEducationalDeck() {
        for (text in listOf("Explain solar system visually", "solar system ko visually samjhao",
            "सौर मंडल को विज़ुअली समझाओ", "teach colors visually", "explain shapes with a diagram",
            "explain solar system without cards", "explain colors not as cards",
            "Explain how an airplane flies visually")) {
            assertNull(text, VisualLessonEngine.requestedDeck(text))
            assertNull(text, VisualLessonEngine.matchLocalLesson(text))
        }
    }

    @Test
    fun ignoresNonEducationalCommands() {
        assertNull(VisualLessonEngine.matchLocalLesson("open youtube"))
        assertTrue(VisualLessonEngine.buildAlphabetLesson('A', 'F').cards.size == 6)
    }

    @Test
    fun buildsTransparentFlowPromptsAndAttachesMediaSafely() {
        val imgPrompt = VisualLessonEngine.buildTransparentFlowPrompt("Apple to Zebra", "A", "Apple", "image", true)
        assertTrue(imgPrompt.contains("#FFFFFF"))
        assertTrue(imgPrompt.contains("transparent PNG"))
        val vidPrompt = VisualLessonEngine.buildTransparentFlowPrompt("Photosynthesis", "", "", "video", true)
        assertTrue(vidPrompt.contains("#00FF00"))

        val lesson = VisualLessonEngine.buildAlphabetLesson('A', 'C')
        VisualLessonState.show(lesson)
        val fakePngUri = "data:image/png;base64," + "A".repeat(80)
        assertTrue(VisualLessonState.attachMedia(lesson.id, cardBadge = "B", imageDataUri = fakePngUri))
        assertEquals(fakePngUri, VisualLessonState.lesson.value!!.cards[1].imageDataUri)
        assertTrue(VisualLessonState.lesson.value!!.cards[1].transparent)
        // Rejects insecure http:// video URLs
        assertTrue(!VisualLessonState.attachMedia(lesson.id, cardBadge = "A", videoUrl = "http://evil.example/v.mp4"))
    }
}
