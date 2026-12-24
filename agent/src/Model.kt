package dev.rocket.agent

/** Plain screen model. No Android classes here, so the search logic is testable on a computer. */
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    val isEmpty get() = right <= left || bottom <= top
    val area get() = (right - left).toLong() * (bottom - top)
    fun contains(x: Int, y: Int) = x >= left && x < right && y >= top && y < bottom
    fun contains(other: Bounds) =
        left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom
    fun within(other: Bounds) =
        Bounds(maxOf(left, other.left), maxOf(top, other.top), minOf(right, other.right), minOf(bottom, other.bottom))
}

class UiNode(
    val className: String = "",
    val text: String = "",
    val description: String = "",
    val hint: String = "",
    val label: String = "",
    val resourceId: String = "",
    val bounds: Bounds = Bounds(0, 0, 1, 1),
    val visible: Boolean = true,
    val enabled: Boolean = true,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val password: Boolean = false,
    /** It holds a password, even when the app shows it now. */
    val secret: Boolean = password,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    /** The app marked the value as wrong. */
    val invalid: Boolean = false,
    val scrollable: Boolean = false,
    /** Where a list has more to show, or null when Android does not tell. */
    val more: Set<Direction>? = null,
    /** Title of a sheet or a dialog drawn inside the window. */
    val pane: String = "",
    val children: List<UiNode> = emptyList(),
    /** The live platform node, opaque to this file. */
    val handle: Any? = null,
) {
    /** Depth first, parents before children: roughly the drawing order. */
    fun walk(visit: (UiNode) -> Unit) {
        visit(this)
        for (child in children) child.walk(visit)
    }

    fun hasEnded(way: Direction) = more != null && way !in more && way.opposite in more

    fun movesAlong(way: Direction) = more == null || way in more || way.opposite in more

    fun hasDescendant(other: UiNode): Boolean = children.any { it === other || it.hasDescendant(other) }
}

enum class Role(val wire: String) {
    BUTTON("button"), FIELD("field"), TEXT("text"), ICON("icon"), TEST_ID("test_id"),
    SWITCH("switch"), CHECKBOX("checkbox"), ITEM("item"), SHEET("sheet"), EITHER("either");

    companion object {
        fun of(wire: String): Role =
            values().firstOrNull { it.wire == wire } ?: throw IllegalArgumentException("Unknown role: $wire")
    }
}

/** What to look for. Without a name it is any element of the role; an index below zero counts from the end. */
data class Target(
    val role: Role,
    val name: String? = null,
    val exact: Boolean = true,
    val has: List<Target> = emptyList(),
    val inside: Target? = null,
    /** On the same line with this one, the closest to it. */
    val near: Target? = null,
    /** For EITHER: whatever of these is found. */
    val any: List<Target> = emptyList(),
    val index: Int? = null,
)

enum class Direction { UP, DOWN, LEFT, RIGHT;
    val opposite get() = when (this) { UP -> DOWN; DOWN -> UP; LEFT -> RIGHT; RIGHT -> LEFT }

    companion object {
        fun of(wire: String): Direction =
            values().firstOrNull { it.name.lowercase() == wire } ?: throw IllegalArgumentException("Unknown direction: $wire")
    }
}
