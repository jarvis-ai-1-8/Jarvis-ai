package ai.skydive.agent.capabilities

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.core.ActivityJournal
import java.util.Locale

data class WindowActionResult(
    val ok: Boolean,
    val action: String,
    val detail: String,
    val activePackage: String = ""
)

data class VisibleWindowSummary(
    val id: Int,
    val title: String,
    val packageName: String,
    val type: String,
    val active: Boolean,
    val focused: Boolean,
    val leftPx: Int,
    val topPx: Int,
    val rightPx: Int,
    val bottomPx: Int
)

/**
 * Arora-inspired native Android window controller:
 * - `list_windows`: enumerates live interactive windows via AccessibilityWindowInfo
 * - `minimize_window`: drops active app to Home cleanly (keeps state in Recents)
 * - `switch_window`: instant Alt+Tab to the previous app via Recents double-tap
 * - `snap_left` / `snap_right` / `split_screen`: enters Android split-screen (`GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN`)
 * - `maximize_window` / `restore_window`: exits split-screen back to full-screen
 * - `close_window`: opens Recents, locates matching app card (or current card), and swipes up to close cleanly
 */
object WindowControlHub {

    private fun recycleNodeSafely(node: AccessibilityNodeInfo?) {
        if (node == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            runCatching { node.recycle() }
        }
    }

    private fun isSplitScreenActive(svc: SkydiveAccessibilityService): Boolean = runCatching {
        val (w, h) = SkydiveAccessibilityService.screenSize(svc)
        val appWindows = svc.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        if (appWindows.size < 2) return@runCatching false
        val rect = Rect()
        val substantial = appWindows.count { win ->
            win.getBoundsInScreen(rect)
            rect.width() > w * 0.25 && rect.height() > h * 0.2
        }
        substantial >= 2
    }.getOrDefault(false)

    fun listWindows(context: Context): List<VisibleWindowSummary> {
        val svc = SkydiveAccessibilityService.instance ?: return emptyList()
        val selfPkg = context.packageName
        val rect = Rect()
        val result = ArrayList<VisibleWindowSummary>()
        runCatching {
            val wins = svc.windows ?: return emptyList()
            for (win in wins) {
                val typeLabel = when (win.type) {
                    AccessibilityWindowInfo.TYPE_APPLICATION -> "app"
                    AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "divider"
                    AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
                    AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "keyboard"
                    else -> continue
                }
                if (typeLabel == "system" || typeLabel == "keyboard") continue
                val root = runCatching { win.root }.getOrNull()
                val pkg = runCatching { root?.packageName?.toString() }.getOrNull().orEmpty()
                recycleNodeSafely(root)
                if (pkg == selfPkg && typeLabel == "app" && !win.isActive) continue
                win.getBoundsInScreen(rect)
                if (ai.skydive.agent.core.JarvisPolicy.protected(context, pkg)) continue
                val rawTitle = runCatching { win.title?.toString() }.getOrNull().orEmpty().trim()
                val title = rawTitle.ifBlank { resolveAppLabel(context, pkg) }
                result.add(
                    VisibleWindowSummary(
                        id = win.id,
                        title = title.ifBlank { typeLabel },
                        packageName = pkg,
                        type = typeLabel,
                        active = win.isActive,
                        focused = win.isFocused,
                        leftPx = rect.left,
                        topPx = rect.top,
                        rightPx = rect.right,
                        bottomPx = rect.bottom
                    )
                )
            }
        }
        return result
    }

    fun perform(context: Context, action: String, appQuery: String? = null): WindowActionResult {
        val svc = SkydiveAccessibilityService.instance
            ?: return WindowActionResult(
                ok = false,
                action = action,
                detail = "Turn on Screen Control in Permissions so I can manage app windows."
            )

        val norm = action.trim().lowercase(Locale.US)
        val currentPkg = SkydiveAccessibilityService.foregroundPackage()

        if (ai.skydive.agent.core.JarvisPolicy.protected(context, currentPkg)) return WindowActionResult(false, norm, "Private screen blocked.", currentPkg)
        val outcome = when (norm) {
            "minimize", "minimize_window" -> {
                val ok = svc.performGlobal("home").ok
                WindowActionResult(
                    ok = ok,
                    action = "minimize_window",
                    detail = if (ok) "Minimized to Home." else "Couldn't minimize right now.",
                    activePackage = currentPkg
                )
            }

            "switch", "switch_window", "last_app", "previous_app" -> {
                SkydiveAccessibilityService.markExpectedTransition(null, 2200L)
                val first = runCatching { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) }.getOrDefault(false)
                if (!first) {
                    WindowActionResult(false, "switch_window", "Couldn't open recent apps to switch.", currentPkg)
                } else {
                    runCatching { Thread.sleep(160L) }
                    val second = runCatching { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) }.getOrDefault(false)
                    WindowActionResult(
                        ok = second,
                        action = "switch_window",
                        detail = if (second) "Switched to your previous app." else "Opened recent apps.",
                        activePackage = SkydiveAccessibilityService.foregroundPackage()
                    )
                }
            }

            "snap_left", "snap_right", "split", "split_screen" -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                    WindowActionResult(false, norm, "Split screen requires Android 7 or newer.", currentPkg)
                } else if (isSplitScreenActive(svc)) {
                    WindowActionResult(true, norm, "Split screen is already active.", currentPkg)
                } else {
                    SkydiveAccessibilityService.markExpectedTransition(null, 2600L)
                    val ok = runCatching {
                        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
                    }.getOrDefault(false)
                    WindowActionResult(
                        ok = ok,
                        action = norm,
                        detail = if (ok) {
                            val side = if (norm == "snap_right") "right" else "left"
                            "Opened split screen ($side) — pick the second app."
                        } else {
                            "This app doesn't support split screen."
                        },
                        activePackage = currentPkg
                    )
                }
            }

            "maximize", "maximize_window", "restore", "restore_window", "fullscreen", "full_screen" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isSplitScreenActive(svc)) {
                    SkydiveAccessibilityService.markExpectedTransition(null, 2400L)
                    val ok = runCatching {
                        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
                    }.getOrDefault(false)
                    WindowActionResult(
                        ok = ok,
                        action = "maximize_window",
                        detail = if (ok) "Returned to full screen." else "Couldn't exit split screen right now.",
                        activePackage = currentPkg
                    )
                } else {
                    WindowActionResult(true, "maximize_window", "Already in full screen.", currentPkg)
                }
            }

            "close", "close_window" -> closeWindow(context, svc, appQuery)

            "list", "list_windows" -> {
                val wins = listWindows(context)
                val summary = if (wins.isEmpty()) {
                    "No active app windows detected."
                } else {
                    "Open windows: " + wins.take(5).joinToString(", ") { it.title }
                }
                WindowActionResult(true, "list_windows", summary, currentPkg)
            }

            else -> WindowActionResult(
                ok = false,
                action = norm,
                detail = "Unknown window action '$action'. Use close_window, minimize_window, maximize_window, restore_window, snap_left, snap_right, switch_window, or list_windows.",
                activePackage = currentPkg
            )
        }

        if (outcome.ok && norm != "list" && norm != "list_windows") {
            ActivityJournal.record(context, "window", outcome.detail, currentPkg)
        }
        return outcome
    }

    private fun closeWindow(
        context: Context,
        svc: SkydiveAccessibilityService,
        appQuery: String?
    ): WindowActionResult {
        val targetLabel = appQuery?.trim()?.takeIf { it.isNotEmpty() }
        val targetPkgBefore = SkydiveAccessibilityService.foregroundPackage()
        if (ai.skydive.agent.core.JarvisPolicy.protected(context, targetPkgBefore) ||
            ai.skydive.agent.core.JarvisPolicy.protected(context, targetLabel.orEmpty()))
            return WindowActionResult(false, "close_window", "Private app blocked.", targetPkgBefore)
        val (w, h) = SkydiveAccessibilityService.screenSize(context)

        SkydiveAccessibilityService.markExpectedTransition(null, 2800L)
        val openedRecents = runCatching {
            svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
        }.getOrDefault(false)
        if (!openedRecents) {
            return WindowActionResult(false, "close_window", "Couldn't open Recents to close the app.", targetPkgBefore)
        }
        svc.waitForWindowChange(350L)
        runCatching { Thread.sleep(90L) }

        val labelToFind = targetLabel ?: resolveAppLabel(context, targetPkgBefore)
        val bounds = findMatchingRecentsCardBounds(svc, labelToFind.lowercase(Locale.US), w, h)
        if (bounds == null) {
            svc.performGlobal("back")
            return WindowActionResult(false, "close_window", "I couldn't identify the $labelToFind card.", targetPkgBefore)
        }
        val cardX = bounds.first.centerX().toFloat()
        val cardY = bounds.first.centerY().toFloat()
        val matchedTitle = bounds.second

        val swiped = svc.swipe(
            startX = cardX,
            startY = cardY.coerceIn(h * 0.35f, h * 0.65f),
            endX = cardX,
            endY = h * 0.06f,
            durationMs = 260L
        ).ok

        if (swiped) {
            runCatching { Thread.sleep(260L) }
            svc.performGlobal("home")
        }

        val label = matchedTitle.ifBlank { targetLabel ?: resolveAppLabel(context, targetPkgBefore).ifBlank { "the app" } }
        return WindowActionResult(
            ok = swiped,
            action = "close_window",
            detail = if (swiped) "Swiped away the $label card." else "Couldn't swipe away $label.",
            activePackage = targetPkgBefore
        )
    }

    private fun findMatchingRecentsCardBounds(
        svc: SkydiveAccessibilityService,
        needle: String,
        screenW: Int,
        screenH: Int
    ): Pair<Rect, String>? {
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return null
        val rect = Rect()
        var best: Pair<Rect, String>? = null

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 18 || best != null) return
            val txt = runCatching { node.text?.toString() }.getOrNull().orEmpty().trim()
            val desc = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty().trim()
            val cand = listOf(txt, desc).firstOrNull { it.equals(needle, true) }
            if (cand != null) {
                runCatching { node.getBoundsInScreen(rect) }
                if (rect.width() > 20 && rect.height() > 20 && rect.left < screenW && rect.top < screenH) {
                    best = Rect(rect) to cand.take(40)
                    return
                }
            }
            val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(60)
            for (i in 0 until count) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                try {
                    walk(child, depth + 1)
                } finally {
                    recycleNodeSafely(child)
                }
            }
        }

        try {
            walk(root, 0)
        } finally {
            recycleNodeSafely(root)
        }
        return best
    }

    private fun resolveAppLabel(context: Context, pkg: String): String {
        if (pkg.isBlank()) return ""
        return runCatching {
            val info = context.packageManager.getApplicationInfo(pkg, 0)
            context.packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))
    }
}
