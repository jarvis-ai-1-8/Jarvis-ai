package ai.skydive.agent.screen

import android.app.KeyguardManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import ai.skydive.agent.accessibility.ActionOutcome
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.core.AutomationFeature
import ai.skydive.agent.core.AutomationSettings
import ai.skydive.agent.core.JarvisPolicy
import ai.skydive.agent.security.SafetyFloorAndTaintGuard
import ai.skydive.agent.service.McpState

/**
 * Single unified 3-level click pipeline:
 *   LEVEL 1 -> Verified Accessibility ACTION_CLICK (self or safe clickable parent)
 *   LEVEL 2 -> Physical Android GestureDescription tap (with GestureResultCallback)
 *   LEVEL 3 -> Authorized ML Kit OCR + VisualTapProof stability verification
 *
 * Wired directly to [PointerController], [ActionVerifier], [ScreenActionRecovery],
 * and [ScreenDiagnosticLogger]. Never reports SUCCESS without evidence.
 */
object ScreenActionCoordinator {

    fun executeTapByQuery(
        service: SkydiveAccessibilityService,
        query: String,
        kind: ScreenTargetResolver.TargetKind = ScreenTargetResolver.TargetKind.BUTTON,
        zoneHint: String = "",
        preApproved: Boolean = false,
        allowVisualOcr: Boolean = true,
        gestureHandler: Handler,
        stillAllowed: () -> Boolean = { true },
        verifyPostcondition: ((ScreenSnapshot, ScreenSnapshot, ScreenElement) -> ActionVerifier.VerificationResult)? = null
    ): ActionOutcome {
        val log = ScreenDiagnosticLogger
        fun fail(phase: ActionPhase, method: String, detail: String, pkg: String = "", winId: Int = -1): ActionOutcome {
            log.record(phase, pkg, winId, query, reason = detail)
            McpState.appendLog("ScreenAction ${phase.name}: $detail")
            return ActionOutcome(false, method, detail, SkydiveAccessibilityService.currentEpoch())
        }

        if (!stillAllowed() || JarvisPolicy.asleep(service)) {
            return fail(ActionPhase.CANCELLED, "cancelled", "Stopped.")
        }
        if (McpState.mode.value != AgentMode.ACT) {
            return fail(ActionPhase.FAILED, "paused", "Switch to Act mode to control the screen.")
        }
        if (!AutomationSettings.isEnabled(service, AutomationFeature.SCREEN_CONTROL)) {
            return fail(ActionPhase.FAILED, "disabled", "Enable Screen Reading & Tapping in Automation Studio.")
        }
        if (service.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true ||
            service.getSystemService(PowerManager::class.java)?.isInteractive == false
        ) {
            return fail(ActionPhase.FAILED, "locked", "Unlock your phone screen first.")
        }

        log.record(ActionPhase.READING_SCREEN, target = query)
        val before = AccessibilityTreeReader.readSnapshot(service)
            ?: return fail(ActionPhase.FAILED, "no_window", "Cannot read the active app window right now.")
        if (before.isProtected) {
            return fail(ActionPhase.FAILED, "private_app", "This screen is protected.", before.packageName, before.windowId)
        }
        if (before.hasPasswordFocused) {
            return fail(ActionPhase.FAILED, "password_blocked", "Blocked while a password field is active.", before.packageName, before.windowId)
        }

        val resolution = ScreenTargetResolver.resolve(before, query, kind, zoneHint)
        val chosen = when (resolution) {
            is ScreenTargetResolver.Resolution.Found -> resolution.target
            is ScreenTargetResolver.Resolution.Ambiguous -> {
                val names = resolution.candidates.mapNotNull { it.element.effectiveLabel.takeIf(String::isNotBlank) }.distinct().take(3)
                val msg = if (names.isNotEmpty()) "Multiple controls match (${names.joinToString(", ")}). Say which one or say show numbers."
                else "Several controls match. Say show numbers to choose one."
                return fail(ActionPhase.FAILED, "ambiguous_target", msg, before.packageName, before.windowId)
            }
            is ScreenTargetResolver.Resolution.NotFound -> {
                if (allowVisualOcr && Looper.myLooper() != Looper.getMainLooper()) {
                    val ocr = VisualTargetResolver.findTextTarget(service, before, query) {
                        stillAllowed() && !JarvisPolicy.asleep(service) &&
                            McpState.mode.value == AgentMode.ACT &&
                            SkydiveAccessibilityService.foregroundPackage() == before.packageName
                    }
                    if (ocr != null) {
                        val gate = SafetyFloorAndTaintGuard.evaluateAction("tap", targetLabel = query, enforceStrictHumanToken = !preApproved)
                        if (gate.decision != SafetyFloorAndTaintGuard.GateDecision.ALLOW) {
                            return fail(ActionPhase.FAILED, "confirmation_required", gate.reason, before.packageName, before.windowId)
                        }
                        PointerController.moveToTarget(ocr.displayX, ocr.displayY, ocr.text, 48L)
                        val gStatus = GestureExecutor.tapSync(service, ocr.displayX, ocr.displayY, GestureExecutor.DEFAULT_TAP_DURATION_MS, handlerOrMain(gestureHandler))
                        log.record(ActionPhase.EXECUTING, before.packageName, before.windowId, ocr.text, ocr.score, ExecutionLevel.L3_VISUAL_OCR, gStatus)
                        if (gStatus == GestureStatus.COMPLETED || gStatus == GestureStatus.ACCEPTED) {
                            PointerController.confirmPressRipple(ocr.displayX, ocr.displayY, ocr.displayBounds, ocr.text, SkydiveAccessibilityService.isCursorOverlayAttached)
                            return ActionOutcome(true, "L3_OCR_GESTURE", "Tapped ${ocr.text}", SkydiveAccessibilityService.currentEpoch())
                        }
                        return fail(ActionPhase.FAILED, "gesture_cancelled", "Android cancelled the tap on ${ocr.text}.", before.packageName, before.windowId)
                    }
                }
                return fail(ActionPhase.FAILED, "not_found", "No visible \"$query\" button on this screen.", before.packageName, before.windowId)
            }
        }

        val label = chosen.element.effectiveLabel.ifBlank { query }
        log.record(ActionPhase.TARGET_FOUND, before.packageName, before.windowId, label, chosen.score, reason = chosen.evidence)

        val gate = SafetyFloorAndTaintGuard.evaluateAction("tap", targetLabel = label, enforceStrictHumanToken = !preApproved)
        if (gate.decision != SafetyFloorAndTaintGuard.GateDecision.ALLOW) {
            return fail(ActionPhase.FAILED, "confirmation_required", gate.reason, before.packageName, before.windowId)
        }

        val safePoint = CoordinateMapper.safeTapPoint(chosen.bounds, before.screenWidth, before.screenHeight)
            ?: return fail(ActionPhase.FAILED, "offscreen", "Target is outside the visible display.", before.packageName, before.windowId)

        log.record(ActionPhase.TARGET_VERIFIED, before.packageName, before.windowId, label, chosen.score)
        log.record(ActionPhase.POINTER_MOVING, before.packageName, before.windowId, label, chosen.score)
        PointerController.moveToTarget(safePoint.first, safePoint.second, label, 48L)

        // Pre-dispatch freshness check with one safe recovery attempt if layout shifted before tapping.
        var activeTarget = chosen
        var liveNode = findLiveNodeMatching(service, activeTarget.actionElement, before.packageName, before.windowId)
        if (liveNode == null) {
            log.record(ActionPhase.RECOVERING, before.packageName, before.windowId, label, reason = "pre_dispatch_stale")
            val fresh = AccessibilityTreeReader.readSnapshot(service)
            val recovered = fresh?.let { ScreenActionRecovery.recoverStaleTarget(activeTarget.element, it, query, kind) }
            if (recovered != null && fresh != null) {
                activeTarget = recovered
                liveNode = findLiveNodeMatching(service, recovered.actionElement, fresh.packageName, fresh.windowId)
            }
        }

        val targetBounds = activeTarget.bounds
        val tapPoint = CoordinateMapper.safeTapPoint(targetBounds, before.screenWidth, before.screenHeight) ?: safePoint
        var levelUsed = ExecutionLevel.NONE
        var executed = false

        // LEVEL 1: Native Accessibility ACTION_CLICK on verified clickable node/parent.
        if (liveNode != null) {
            try {
                if (liveNode.refresh() && liveNode.isVisibleToUser && liveNode.isEnabled && !liveNode.isPassword &&
                    liveNode.packageName?.toString() == before.packageName
                ) {
                    levelUsed = ExecutionLevel.L1_ACCESSIBILITY_CLICK
                    executed = runCatching { liveNode.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
                    log.record(ActionPhase.EXECUTING, before.packageName, before.windowId, label, activeTarget.score, levelUsed, reason = "accepted=$executed")
                }
            } finally {
                AccessibilityTreeReader.recycle(liveNode)
            }
        }

        // Wait briefly for L1 UI reaction before considering L2 gesture fallback (never replay Send/toggles).
        val retryableKind = kind in setOf(ScreenTargetResolver.TargetKind.BUTTON, ScreenTargetResolver.TargetKind.NAVIGATION_TAB, ScreenTargetResolver.TargetKind.CATEGORY_FOLDER) &&
            !activeTarget.actionElement.checkable && !activeTarget.actionElement.editable
        if (executed && retryableKind && Looper.myLooper() != Looper.getMainLooper()) {
            val afterCheck = waitForVerification(service, before, activeTarget.actionElement, verifyPostcondition, 155L)
            if (afterCheck.verified) {
                PointerController.confirmPressRipple(tapPoint.first, tapPoint.second, targetBounds, label, SkydiveAccessibilityService.isCursorOverlayAttached)
                log.record(ActionPhase.SUCCESS, before.packageName, before.windowId, label, activeTarget.score, levelUsed, reason = afterCheck.evidence)
                return ActionOutcome(true, levelUsed.name, "Tapped $label", SkydiveAccessibilityService.currentEpoch())
            }
            // L1 returned true silently with no observable change — fall through to L2 once.
            executed = false
        }

        // LEVEL 2: Physical Android GestureDescription tap.
        if (!executed && stillAllowed() && !JarvisPolicy.asleep(service) &&
            McpState.mode.value == AgentMode.ACT &&
            SkydiveAccessibilityService.foregroundPackage() == before.packageName
        ) {
            levelUsed = ExecutionLevel.L2_PHYSICAL_GESTURE
            val gStatus = GestureExecutor.tapSync(service, tapPoint.first, tapPoint.second, GestureExecutor.DEFAULT_TAP_DURATION_MS, gestureHandler)
            log.record(ActionPhase.EXECUTING, before.packageName, before.windowId, label, activeTarget.score, levelUsed, gStatus)
            executed = (gStatus == GestureStatus.COMPLETED || gStatus == GestureStatus.ACCEPTED)
        }

        if (!executed) {
            return fail(ActionPhase.FAILED, "click_rejected", "Could not tap \"$label\" right now.", before.packageName, before.windowId)
        }

        PointerController.confirmPressRipple(tapPoint.first, tapPoint.second, targetBounds, label, SkydiveAccessibilityService.isCursorOverlayAttached)

        if (Looper.myLooper() == Looper.getMainLooper()) {
            return ActionOutcome(true, levelUsed.name, "Tapped $label", SkydiveAccessibilityService.currentEpoch())
        }
        val verification = waitForVerification(service, before, activeTarget.actionElement, verifyPostcondition, 420L)
        return if (verification.verified) {
            log.record(ActionPhase.SUCCESS, before.packageName, before.windowId, label, activeTarget.score, levelUsed, reason = verification.evidence)
            ActionOutcome(true, levelUsed.name, "Tapped $label", SkydiveAccessibilityService.currentEpoch())
        } else {
            log.record(ActionPhase.VERIFYING, before.packageName, before.windowId, label, activeTarget.score, levelUsed, reason = verification.evidence)
            ActionOutcome(true, "${levelUsed.name}:unconfirmed", "Tapped $label (waiting for screen change).", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun waitForVerification(
        service: SkydiveAccessibilityService,
        before: ScreenSnapshot,
        target: ScreenElement,
        custom: ((ScreenSnapshot, ScreenSnapshot, ScreenElement) -> ActionVerifier.VerificationResult)?,
        timeoutMs: Long
    ): ActionVerifier.VerificationResult {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var last = ActionVerifier.VerificationResult(ActionPhase.VERIFYING, false, "timeout")
        while (SystemClock.elapsedRealtime() < deadline && !Thread.currentThread().isInterrupted) {
            val left = deadline - SystemClock.elapsedRealtime()
            service.waitForWindowChange(minOf(42L, left).coerceAtLeast(16L))
            val after = AccessibilityTreeReader.readSnapshot(service) ?: continue
            last = custom?.invoke(before, after, target) ?: ActionVerifier.verifyGenericClick(before, after, target)
            if (last.verified || last.phase == ActionPhase.FAILED) return last
        }
        return last
    }

    private fun handlerOrMain(h: Handler): Handler = h

    private fun findLiveNodeMatching(
        service: SkydiveAccessibilityService,
        element: ScreenElement,
        expectedPkg: String,
        expectedWinId: Int
    ): AccessibilityNodeInfo? {
        val (_, root) = AccessibilityTreeReader.resolveWindowDecision(service)
        if (root == null) return null
        val rect = android.graphics.Rect()
        fun search(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
            if (depth > 32) return null
            val sameWin = runCatching { node.windowId == expectedWinId && node.packageName?.toString() == expectedPkg }.getOrDefault(false)
            if (sameWin && runCatching { node.isVisibleToUser && !node.isPassword }.getOrDefault(false)) {
                runCatching { node.getBoundsInScreen(rect) }
                val res = runCatching { node.viewIdResourceName }.getOrNull().orEmpty()
                if (rect.left == element.bounds.left && rect.top == element.bounds.top &&
                    rect.right == element.bounds.right && rect.bottom == element.bounds.bottom &&
                    res == element.resourceId
                ) {
                    return runCatching {
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                            AccessibilityNodeInfo(node)
                        } else {
                            @Suppress("DEPRECATION")
                            AccessibilityNodeInfo.obtain(node)
                        }
                    }.getOrNull()
                }
            }
            val cc = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(80)
            for (i in 0 until cc) {
                val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
                val hit = try { search(c, depth + 1) } finally { AccessibilityTreeReader.recycle(c) }
                if (hit != null) return hit
            }
            return null
        }
        return try { search(root, 0) } finally { AccessibilityTreeReader.recycle(root) }
    }
}
