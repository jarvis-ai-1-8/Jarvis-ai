package ai.skydive.agent.screen

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.core.JarvisPolicy
import ai.skydive.agent.security.SafetyFloorAndTaintGuard
import ai.skydive.agent.service.McpState

/**
 * Authoritative Accessibility tree reader using [ActiveWindowResolver] to build
 * immutable [ScreenSnapshot] instances without touching or clobbering action caches.
 */
object AccessibilityTreeReader {

    private const val MAX_DEPTH = 32
    private const val MAX_VISITED = 3200

    fun resolveWindowDecision(service: AccessibilityService): Pair<ActiveWindowResolver.Decision, AccessibilityNodeInfo?> {
        val (screenW, screenH) = SkydiveAccessibilityService.screenSize(service)
        val activeRoot = runCatching { service.rootInActiveWindow }.getOrNull()
        val winList = runCatching { service.windows }.getOrNull().orEmpty()
        val candidates = ArrayList<ActiveWindowResolver.WindowCandidate>(winList.size)
        val rootMap = HashMap<Int, AccessibilityNodeInfo>()

        for (w in winList) {
            val r = runCatching { w.root }.getOrNull() ?: continue
            val pkg = runCatching { r.packageName?.toString() }.getOrNull().orEmpty()
            val rect = Rect().also { runCatching { w.getBoundsInScreen(it) } }
            val mappedType = when (w.type) {
                AccessibilityWindowInfo.TYPE_APPLICATION -> ActiveWindowResolver.TYPE_APPLICATION
                AccessibilityWindowInfo.TYPE_INPUT_METHOD -> ActiveWindowResolver.TYPE_INPUT_METHOD
                AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> ActiveWindowResolver.TYPE_ACCESSIBILITY_OVERLAY
                else -> ActiveWindowResolver.TYPE_SYSTEM
            }
            candidates.add(
                ActiveWindowResolver.WindowCandidate(
                    windowId = w.id,
                    packageName = pkg,
                    type = mappedType,
                    isActive = w.isActive,
                    isFocused = w.isFocused,
                    layer = w.layer,
                    bounds = IntRect(rect.left, rect.top, rect.right, rect.bottom)
                )
            )
            rootMap[w.id] = r
        }

        val activeCand = activeRoot?.let { r ->
            val pkg = runCatching { r.packageName?.toString() }.getOrNull().orEmpty()
            val winId = runCatching { r.windowId }.getOrDefault(-1)
            val matched = candidates.firstOrNull { it.windowId == winId }
            val rect = Rect().also { runCatching { r.getBoundsInScreen(it) } }
            matched ?: ActiveWindowResolver.WindowCandidate(
                windowId = winId,
                packageName = pkg,
                type = ActiveWindowResolver.TYPE_APPLICATION,
                isActive = true,
                isFocused = true,
                layer = 0,
                bounds = IntRect(rect.left, rect.top, rect.right, rect.bottom)
            )
        }

        val decision = ActiveWindowResolver.selectActiveWindow(
            activeRoot = activeCand,
            windows = candidates,
            ownPackage = service.packageName,
            appInForeground = McpState.appInForeground.value,
            inPipMode = McpState.inPipMode.value,
            displayHeight = screenH
        )

        var chosenNode: AccessibilityNodeInfo? = null
        if (decision is ActiveWindowResolver.Decision.Selected) {
            chosenNode = if (activeCand != null && activeCand.windowId == decision.window.windowId && activeRoot != null) {
                activeRoot
            } else {
                rootMap.remove(decision.window.windowId)
            }
        }
        if (chosenNode !== activeRoot) recycle(activeRoot)
        for (unused in rootMap.values) recycle(unused)
        return decision to chosenNode
    }

    fun readSnapshot(service: AccessibilityService, maxNodes: Int = 280): ScreenSnapshot? {
        val (decision, root) = resolveWindowDecision(service)
        if (decision !is ActiveWindowResolver.Decision.Selected || root == null) {
            recycle(root)
            return null
        }
        val window = decision.window
        val (screenW, screenH) = SkydiveAccessibilityService.screenSize(service)
        val rotation = currentRotation(service)
        val isProtected = JarvisPolicy.protected(service, window.packageName)
        if (isProtected) {
            recycle(root)
            return ScreenSnapshot(
                packageName = window.packageName,
                windowId = window.windowId,
                windowLayer = window.layer,
                generation = ScreenStateEngine.currentGeneration(),
                contentRevision = ScreenStateEngine.currentContentRevision(),
                timestampMs = System.currentTimeMillis(),
                screenWidth = screenW,
                screenHeight = screenH,
                rotation = rotation,
                windowBounds = window.bounds,
                elements = emptyList(),
                hasPasswordFocused = false,
                isProtected = true
            )
        }

        val elements = ArrayList<ScreenElement>(minOf(maxNodes, 128))
        var passwordFocused = false
        var visited = 0
        val rect = Rect()

        fun visit(node: AccessibilityNodeInfo, depth: Int, parentClickableIdx: Int) {
            if (depth > MAX_DEPTH || ++visited > MAX_VISITED || elements.size >= maxNodes) return
            val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
            val password = runCatching { SafetyFloorAndTaintGuard.isSecureOrPasswordNode(node) }.getOrDefault(false)
            val focused = runCatching { node.isFocused }.getOrDefault(false)
            if (password && focused && visible) passwordFocused = true

            var nextParentClickable = parentClickableIdx
            if (visible) {
                runCatching { node.getBoundsInScreen(rect) }
                val bounds = IntRect(rect.left, rect.top, rect.right, rect.bottom)
                val clickable = runCatching { node.isClickable }.getOrDefault(false)
                val scrollable = runCatching { node.isScrollable }.getOrDefault(false)
                val hasClickAction = !password && !scrollable && runCatching {
                    node.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } == true
                }.getOrDefault(false)
                val editable = runCatching { node.isEditable }.getOrDefault(false)
                val enabled = runCatching { node.isEnabled }.getOrDefault(true)
                val selected = runCatching { node.isSelected }.getOrDefault(false)
                val checkable = runCatching { node.isCheckable }.getOrDefault(false)
                val checked = runCatching { node.isChecked }.getOrDefault(false)
                val longClickable = runCatching { node.isLongClickable }.getOrDefault(false)
                val showingHint = editable && runCatching { node.isShowingHintText }.getOrDefault(false)
                val rawText = if (password || showingHint) "" else runCatching { node.text?.toString() }.getOrNull().orEmpty().trim()
                val contentDesc = if (password) "" else runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty().trim()
                val rawHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !password) {
                    runCatching { node.hintText?.toString() }.getOrNull().orEmpty().trim()
                } else ""
                val hint = rawHint.ifBlank { if (showingHint && !password) runCatching { node.text?.toString() }.getOrNull().orEmpty().trim() else "" }
                val resId = runCatching { node.viewIdResourceName }.getOrNull().orEmpty()
                val cls = runCatching { node.className?.toString() }.getOrNull().orEmpty().substringAfterLast('.')

                val keep = bounds.isValid && (
                    clickable || hasClickAction || editable || scrollable || checkable || password ||
                        rawText.isNotEmpty() || contentDesc.isNotEmpty() || hint.isNotEmpty()
                    )
                if (keep) {
                    val idx = elements.size
                    elements.add(
                        ScreenElement(
                            index = idx,
                            id = "#E${idx + 1}",
                            text = rawText.take(2048),
                            contentDescription = contentDesc.take(512),
                            hint = hint.take(256),
                            resourceId = resId,
                            className = cls,
                            bounds = bounds,
                            parentClickableIndex = parentClickableIdx,
                            depth = depth,
                            clickable = clickable,
                            hasClickAction = hasClickAction,
                            longClickable = longClickable,
                            editable = editable,
                            enabled = enabled,
                            selected = selected,
                            checkable = checkable,
                            checked = checked,
                            focused = focused,
                            scrollable = scrollable,
                            password = password,
                            visible = true
                        )
                    )
                    if ((clickable || hasClickAction) && !scrollable && !password) {
                        nextParentClickable = idx
                    }
                }
            }

            if (password || visited >= MAX_VISITED || elements.size >= maxNodes) return
            val cc = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(80)
            for (i in 0 until cc) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                try { visit(child, depth + 1, nextParentClickable) } finally { recycle(child) }
            }
        }

        return try {
            visit(root, 0, -1)
            val snap = ScreenSnapshot(
                packageName = window.packageName,
                windowId = window.windowId,
                windowLayer = window.layer,
                generation = ScreenStateEngine.currentGeneration(),
                contentRevision = ScreenStateEngine.currentContentRevision(),
                timestampMs = System.currentTimeMillis(),
                screenWidth = screenW,
                screenHeight = screenH,
                rotation = rotation,
                windowBounds = window.bounds,
                elements = elements,
                hasPasswordFocused = passwordFocused,
                isProtected = false
            )
            ScreenStateEngine.publish(snap)
        } finally {
            recycle(root)
        }
    }

    private fun currentRotation(context: Context): Int = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.display?.rotation ?: 0
        } else {
            @Suppress("DEPRECATION")
            (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation ?: 0
        }
    }.getOrDefault(0)

    fun recycle(node: AccessibilityNodeInfo?) {
        if (node == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            runCatching { node.recycle() }
        }
    }
}
