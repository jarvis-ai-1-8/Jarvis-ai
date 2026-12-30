package ai.skydive.agent.screen

import ai.skydive.agent.automation.ScreenCommands
import java.util.Locale

/**
 * Pure-JVM evidence-based postcondition verifier.
 *
 * Distinguishes submission/gesture completion from verified destination state.
 * Never reports SUCCESS without concrete matching evidence.
 */
object ActionVerifier {

    data class VerificationResult(
        val phase: ActionPhase,
        val verified: Boolean,
        val evidence: String
    )

    private val BACK_IDS = setOf("up", "back", "back_button", "navigate_up", "toolbar_back")
    private val BACK_LABELS = setOf("back", "navigate up", "go back", "वापस", "पीछे")
    private val HEADING_IDS = setOf("toolbar_title", "action_bar_title", "breadcrumb", "breadcrumb_title", "page_title")
    private val CATEGORY_SET = setOf("photos", "videos", "audio", "apks", "archives", "apps", "documents", "downloads")
    private val REELS_VIEWER_IDS = setOf(
        "clips_viewer_view_pager", "clips_viewer_container", "reels_viewer", "clips_video_container",
        "reel_like_button", "reel_comment_button", "clips_author_username", "like_button"
    )
    private val PROFILE_HEADER_WORDS = setOf("followers", "following", "posts", "फ़ॉलोअर्स", "फॉलोअर्स", "फ़ॉलोइंग", "फॉलोइंग", "पोस्ट")

    fun verifyFolderOpen(before: ScreenSnapshot?, after: ScreenSnapshot, folderName: String): VerificationResult {
        if (before != null && after.packageName != before.packageName) {
            return VerificationResult(ActionPhase.FAILED, false, "app_changed:${after.packageName}")
        }
        val targetAlias = ScreenTargetResolver.canonicalAlias(folderName) ?: ScreenTargetResolver.normalizeNavLabel(folderName)
        val hasBack = after.visibleElements.any { el ->
            el.bounds.centerY < after.screenHeight * 0.16f &&
                (el.shortResourceId.lowercase(Locale.US) in BACK_IDS ||
                    el.effectiveLabel.lowercase(Locale.US) in BACK_LABELS)
        }
        val gridCategories = after.visibleElements
            .mapNotNull { ScreenTargetResolver.canonicalAlias(it.effectiveLabel) }
            .filter { it in CATEGORY_SET }
            .distinct()
        val hasHeading = after.visibleElements.any { el ->
            val alias = ScreenTargetResolver.canonicalAlias(el.effectiveLabel) ?: ScreenTargetResolver.normalizeNavLabel(el.effectiveLabel)
            val matches = alias == targetAlias
            val inHeader = el.bounds.centerY < after.screenHeight * 0.20f
            val isTitleId = el.shortResourceId.lowercase(Locale.US) in HEADING_IDS
            matches && inHeader && (isTitleId || el.selected || (hasBack && gridCategories.size < 3) || (!el.clickable && gridCategories.size < 3))
        }
        val gridDisappeared = before != null &&
            before.visibleElements.mapNotNull { ScreenTargetResolver.canonicalAlias(it.effectiveLabel) }.count { it in CATEGORY_SET } >= 3 &&
            gridCategories.size < 3

        return when {
            hasHeading -> VerificationResult(ActionPhase.SUCCESS, true, "folder_heading:$folderName")
            gridDisappeared && hasBack -> VerificationResult(ActionPhase.SUCCESS, true, "grid_exited_with_back:$folderName")
            else -> VerificationResult(ActionPhase.VERIFYING, false, "folder_unconfirmed:$folderName")
        }
    }

    fun verifyReelsOpen(after: ScreenSnapshot): VerificationResult {
        val headerTexts = after.visibleElements
            .filter { it.bounds.centerY <= after.screenHeight * 0.43f }
            .joinToString(" ") { it.effectiveLabel.lowercase(Locale.US) }
        val isProfile = PROFILE_HEADER_WORDS.count { it in headerTexts } >= 2
        if (isProfile) {
            return VerificationResult(ActionPhase.FAILED, false, "profile_opened_instead_of_reels")
        }
        val reelsTabSelected = after.visibleElements.any { el ->
            val alias = ScreenTargetResolver.canonicalAlias(el.effectiveLabel)
            val idLow = el.shortResourceId.lowercase(Locale.US)
            el.selected && (alias == "reels" || idLow in setOf("clips_tab", "reels_tab", "tab_reels"))
        }
        val viewerPresent = after.visibleElements.any { el ->
            el.shortResourceId.lowercase(Locale.US) in REELS_VIEWER_IDS ||
                (el.scrollable && el.bounds.height >= after.screenHeight * 0.65f &&
                    el.className.contains("Pager", ignoreCase = true))
        }
        return if (reelsTabSelected || viewerPresent) {
            VerificationResult(ActionPhase.SUCCESS, true, if (reelsTabSelected) "reels_tab_selected" else "reels_viewer_visible")
        } else {
            VerificationResult(ActionPhase.VERIFYING, false, "reels_unconfirmed")
        }
    }

    fun verifyChatHeader(after: ScreenSnapshot, expectedTitle: String): VerificationResult {
        val cleanExpected = ScreenCommands.stripEmojisAndDecorations(expectedTitle).trim().lowercase(Locale.US).removePrefix("@")
        if (cleanExpected.isEmpty()) return VerificationResult(ActionPhase.FAILED, false, "empty_expected_title")
        val matched = after.visibleElements.any { el ->
            !el.editable && !el.scrollable &&
                el.bounds.centerY < after.screenHeight * 0.16f &&
                el.bounds.height < after.screenHeight * 0.12f &&
                ScreenCommands.stripEmojisAndDecorations(el.effectiveLabel.substringBefore('\n').substringBefore(','))
                    .trim().lowercase(Locale.US).removePrefix("@") == cleanExpected
        }
        return if (matched) {
            VerificationResult(ActionPhase.SUCCESS, true, "chat_header:$expectedTitle")
        } else {
            VerificationResult(ActionPhase.VERIFYING, false, "chat_header_unconfirmed")
        }
    }

    fun verifyTextEntered(after: ScreenSnapshot, expectedText: String, targetResourceId: String = ""): VerificationResult {
        val editors = after.visibleElements.filter {
            it.editable && (targetResourceId.isBlank() || it.resourceId == targetResourceId)
        }
        val match = editors.firstOrNull { it.text.trim() == expectedText.trim() }
        return if (match != null) {
            VerificationResult(ActionPhase.SUCCESS, true, "editor_text_verified")
        } else {
            VerificationResult(ActionPhase.VERIFYING, false, "editor_text_unconfirmed")
        }
    }

    fun verifyPromptSubmitted(after: ScreenSnapshot, promptText: String): VerificationResult {
        val clean = promptText.trim()
        val stillInEditor = after.visibleElements.any { it.editable && it.text.trim() == clean }
        val inConversation = after.visibleElements.any { !it.editable && it.effectiveLabel.trim() == clean }
        return when {
            !stillInEditor && inConversation -> VerificationResult(ActionPhase.SUCCESS, true, "prompt_visible_in_chat")
            stillInEditor -> VerificationResult(ActionPhase.VERIFYING, false, "prompt_still_in_editor")
            else -> VerificationResult(ActionPhase.VERIFYING, false, "prompt_submission_unconfirmed")
        }
    }

    fun verifyGenericClick(
        before: ScreenSnapshot,
        after: ScreenSnapshot,
        target: ScreenElement
    ): VerificationResult {
        if (after.packageName != before.packageName) {
            return VerificationResult(ActionPhase.SUCCESS, true, "package_changed:${after.packageName}")
        }
        if (after.windowId != before.windowId) {
            return VerificationResult(ActionPhase.SUCCESS, true, "window_changed:${after.windowId}")
        }
        val afterSame = after.elements.firstOrNull {
            it.resourceId == target.resourceId &&
                it.bounds == target.bounds &&
                it.className == target.className
        }
        if (afterSame == null) {
            return VerificationResult(ActionPhase.SUCCESS, true, "target_replaced_or_navigated")
        }
        if (afterSame.checked != target.checked) {
            return VerificationResult(ActionPhase.SUCCESS, true, "checked_toggled:${afterSame.checked}")
        }
        if (afterSame.selected != target.selected) {
            return VerificationResult(ActionPhase.SUCCESS, true, "selected_changed:${afterSame.selected}")
        }
        if (afterSame.focused != target.focused) {
            return VerificationResult(ActionPhase.SUCCESS, true, "focus_changed:${afterSame.focused}")
        }
        return VerificationResult(ActionPhase.VERIFYING, false, "no_observable_change")
    }
}
