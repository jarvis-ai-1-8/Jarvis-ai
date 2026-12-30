package ai.skydive.agent.screen

import ai.skydive.agent.accessibility.ScreenReliability

/**
 * Authoritative pure-JVM window resolver shared by AccessibilityTreeReader,
 * SkydiveAccessibilityService, and ScreenActionCoordinator.
 *
 * Prevents accidentally reading/clicking our own floating robot, cursor arrow,
 * accessibility overlay, IME keyboard, SystemUI shade, or background apps while
 * cleanly supporting Android split-screen and multi-window layouts.
 */
object ActiveWindowResolver {

    const val TYPE_APPLICATION = 1
    const val TYPE_INPUT_METHOD = 2
    const val TYPE_SYSTEM = 3
    const val TYPE_ACCESSIBILITY_OVERLAY = 4

    data class WindowCandidate(
        val windowId: Int,
        val packageName: String,
        val type: Int,
        val isActive: Boolean,
        val isFocused: Boolean,
        val layer: Int,
        val bounds: IntRect
    )

    sealed class Decision {
        data class Selected(val window: WindowCandidate) : Decision()
        data class Blocked(val reason: String, val packageName: String = "") : Decision()
        object None : Decision()
    }

    fun selectActiveWindow(
        activeRoot: WindowCandidate?,
        windows: List<WindowCandidate>,
        ownPackage: String,
        appInForeground: Boolean,
        inPipMode: Boolean,
        displayHeight: Int
    ): Decision {
        if (activeRoot != null && isUsableAppWindow(activeRoot, ownPackage)) {
            return Decision.Selected(activeRoot)
        }

        val activePkg = activeRoot?.packageName.orEmpty()
        if (activePkg.contains("permissioncontroller", ignoreCase = true)) {
            return Decision.Blocked("permission_dialog", activePkg)
        }
        if (activePkg == "android") {
            return Decision.Blocked("system_dialog", activePkg)
        }
        if (activePkg == ownPackage && appInForeground && !inPipMode) {
            return Decision.Blocked("own_app_foreground", activePkg)
        }
        if (activePkg == "com.android.systemui" &&
            windows.any { w -> w.isActive && w.packageName == "com.android.systemui" && w.bounds.height > displayHeight * 0.42f }
        ) {
            return Decision.Blocked("system_shade", activePkg)
        }

        // Ignore our own overlays, keyboards, and system chrome; choose focused -> active -> top layer app window.
        val chosen = windows
            .filter { w -> isUsableAppWindow(w, ownPackage) }
            .sortedWith(
                compareByDescending<WindowCandidate> { it.isFocused }
                    .thenByDescending { it.isActive }
                    .thenByDescending { it.layer }
            )
            .firstOrNull()

        return if (chosen != null) Decision.Selected(chosen) else Decision.None
    }

    fun isUsableAppWindow(window: WindowCandidate, ownPackage: String): Boolean =
        window.type == TYPE_APPLICATION &&
            ScreenReliability.appWindow(window.packageName, ownPackage)
}
