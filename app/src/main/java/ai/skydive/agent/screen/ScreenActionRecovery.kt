package ai.skydive.agent.screen

/**
 * Single safe pre-dispatch stale-target recovery.
 * Never replays an action that was already accepted/dispatched!
 */
object ScreenActionRecovery {

    fun recoverStaleTarget(
        original: ScreenElement,
        freshSnapshot: ScreenSnapshot,
        query: String,
        kind: ScreenTargetResolver.TargetKind
    ): ScreenTargetResolver.Candidate? {
        if (freshSnapshot.isProtected || freshSnapshot.hasPasswordFocused) return null
        val resolution = ScreenTargetResolver.resolve(freshSnapshot, query, kind)
        val found = (resolution as? ScreenTargetResolver.Resolution.Found)?.target ?: return null
        val sameRes = original.resourceId.isBlank() || found.actionElement.resourceId == original.resourceId
        val sameLabel = original.effectiveLabel.isBlank() ||
            ScreenTargetResolver.normalizeNavLabel(found.element.effectiveLabel) ==
            ScreenTargetResolver.normalizeNavLabel(original.effectiveLabel)
        return if (sameRes && sameLabel && !found.actionElement.password) found else null
    }
}
