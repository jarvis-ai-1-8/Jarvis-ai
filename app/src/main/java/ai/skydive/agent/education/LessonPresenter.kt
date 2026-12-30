package ai.skydive.agent.education

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import ai.skydive.agent.MainActivity
import ai.skydive.agent.core.JarvisPolicy
import ai.skydive.agent.service.McpState
import java.util.Locale

/** All lesson sources use the same in-app deck. An ordinary chat reply cannot replace it. */
object LessonPresenter {
    const val ACTION_SHOW = "ai.skydive.agent.action.SHOW_LESSON"

    fun present(context: Context, lesson: VisualLesson) {
        if (JarvisPolicy.sleeping || lesson.cards.isEmpty()) return
        VisualLessonState.show(lesson)
        if (McpState.appInForeground.value || !McpState.isInLiveCall.value ||
            context.getSystemService(KeyguardManager::class.java).isDeviceLocked) return
        // An explicit teaching request from a floating call should open its full-size panel.
        // If Android restricts background launch the same deck stays ready when the user returns.
        val open = Intent(context, MainActivity::class.java).apply {
            action = ACTION_SHOW
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        runCatching { context.startActivity(open) }
            .onFailure { McpState.setCaption("Open the call to view your lesson cards.") }
    }

    fun handle(context: Context, input: String): String? {
        val text = input.lowercase(Locale.US).trim().trimEnd('!', '?', '.', '।')
        if (VisualLessonState.lesson.value != null) {
            when (text) {
                "close lesson", "hide cards", "close cards", "कार्ड बंद करो", "lesson band karo" -> {
                    VisualLessonState.dismiss()
                    return "Lesson closed."
                }
                "next card", "next letter", "agla card", "अगला कार्ड", "अगला अक्षर" ->
                    return VisualLessonState.step(1)?.spokenLineFor()
                "previous card", "previous letter", "pichla card", "पिछला कार्ड", "पिछला अक्षर" ->
                    return VisualLessonState.step(-1)?.spokenLineFor()
            }
        }
        if (ai.skydive.agent.brain.BriefingRequest.wantsImage(text)) {
            VisualLessonState.dismiss()
            return null
        }
        val lesson = VisualLessonEngine.requestedDeck(text) ?: return null
        present(context, lesson)
        return lesson.spokenIntro.ifBlank { lesson.spokenLineFor() }
    }
}
