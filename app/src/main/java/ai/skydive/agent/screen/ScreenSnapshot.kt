package ai.skydive.agent.screen

import ai.skydive.agent.accessibility.UiNodeSnapshot

/**
 * Explicit lifecycle state machine for every local screen action.
 * UI layers and voice responses must never report SUCCESS without ActionVerifier evidence.
 */
enum class ActionPhase {
    IDLE,
    LISTENING,
    UNDERSTANDING,
    READING_SCREEN,
    TARGET_FOUND,
    TARGET_VERIFIED,
    POINTER_MOVING,
    EXECUTING,
    VERIFYING,
    SUCCESS,
    RECOVERING,
    FAILED,
    CANCELLED
}

enum class ExecutionLevel {
    NONE,
    L1_ACCESSIBILITY_CLICK,
    L2_PHYSICAL_GESTURE,
    L3_VISUAL_OCR
}

enum class GestureStatus {
    SUBMITTED,
    ACCEPTED,
    COMPLETED,
    CANCELLED,
    FAILED,
    BLOCKED
}

/** Pure-JVM rectangle so targeting, mapping, and verification logic run cleanly in JUnit. */
data class IntRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val area: Long get() = width.toLong() * height.toLong()
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val isValid: Boolean get() = width > 0 && height > 0

    fun contains(x: Float, y: Float): Boolean =
        x >= left && x < right && y >= top && y < bottom

    fun encloses(other: IntRect): Boolean =
        left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

    fun strictlyEncloses(other: IntRect): Boolean =
        area > other.area && encloses(other)
}

/** Immutable element captured from an Android accessibility window tree. */
data class ScreenElement(
    val index: Int,
    val id: String,
    val text: String,
    val contentDescription: String,
    val hint: String,
    val resourceId: String,
    val className: String,
    val bounds: IntRect,
    val parentClickableIndex: Int = -1,
    val depth: Int = 0,
    val clickable: Boolean = false,
    val hasClickAction: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val enabled: Boolean = true,
    val selected: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val focused: Boolean = false,
    val scrollable: Boolean = false,
    val password: Boolean = false,
    val visible: Boolean = true
) {
    val effectiveLabel: String
        get() = text.ifBlank { contentDescription }.ifBlank { hint }.trim()

    val shortResourceId: String
        get() = resourceId.substringAfterLast('/', resourceId).trim()

    val isActionable: Boolean
        get() = enabled && !password && (clickable || hasClickAction)

    fun toUiNodeSnapshot(screenWidth: Int, screenHeight: Int): UiNodeSnapshot {
        val sw = screenWidth.coerceAtLeast(1).toFloat()
        val sh = screenHeight.coerceAtLeast(1).toFloat()
        val l = bounds.left.coerceIn(0, screenWidth)
        val t = bounds.top.coerceIn(0, screenHeight)
        val r = bounds.right.coerceIn(l, screenWidth)
        val b = bounds.bottom.coerceIn(t, screenHeight)
        return UiNodeSnapshot(
            id = id,
            label = if (password) "" else effectiveLabel.take(160),
            hint = if (password) "" else hint.take(120),
            className = className,
            viewIdResourceName = resourceId,
            leftPx = l,
            topPx = t,
            rightPx = r,
            bottomPx = b,
            normCenterX = (((l + r) / 2f) / sw).coerceIn(0f, 1f),
            normCenterY = (((t + b) / 2f) / sh).coerceIn(0f, 1f),
            clickable = clickable || hasClickAction,
            editable = editable,
            scrollable = scrollable,
            checked = checked,
            focused = focused,
            password = password,
            selected = selected
        )
    }

    companion object {
        fun fromUiNodeSnapshot(node: UiNodeSnapshot, index: Int): ScreenElement = ScreenElement(
            index = index,
            id = node.id,
            text = node.label,
            contentDescription = "",
            hint = node.hint,
            resourceId = node.viewIdResourceName,
            className = node.className,
            bounds = IntRect(node.leftPx, node.topPx, node.rightPx, node.bottomPx),
            clickable = node.clickable,
            hasClickAction = node.clickable,
            editable = node.editable,
            enabled = true,
            selected = node.selected,
            checked = node.checked,
            focused = node.focused,
            scrollable = node.scrollable,
            password = node.password,
            visible = true
        )
    }
}

/** Immutable point-in-time snapshot of the authoritative active application window. */
data class ScreenSnapshot(
    val packageName: String,
    val windowId: Int,
    val windowLayer: Int,
    val generation: Long,
    val contentRevision: Long,
    val timestampMs: Long,
    val screenWidth: Int,
    val screenHeight: Int,
    val rotation: Int,
    val windowBounds: IntRect,
    val elements: List<ScreenElement>,
    val hasPasswordFocused: Boolean = false,
    val isProtected: Boolean = false
) {
    val interactiveElements: List<ScreenElement>
        get() = elements.filter { it.isActionable && it.visible }

    val visibleElements: List<ScreenElement>
        get() = elements.filter { it.visible && !it.password }
}
