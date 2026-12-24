package dev.rocket.agent

/** Suggests how to name an element in a test. Every suggestion is checked: it finds this element and nothing else. */
object Locators {
    private const val LONGEST_NAME = 60
    private const val LIMIT = 4

    /** What a person sees at the point, and the button, field or switch it belongs to when that is another element. */
    fun at(root: UiNode, x: Int, y: Int): List<UiNode> {
        var named: UiNode? = null
        var withId: UiNode? = null
        root.walk { node ->
            if (node.visible && !node.bounds.isEmpty && node.bounds.contains(x, y)) {
                if (node.isTouchable() || Matcher.names(node, Role.TEXT).isNotEmpty()) named = node
                else if (node.resourceId.isNotEmpty()) withId = node
            }
        }
        val seen = named ?: withId ?: return emptyList()
        return listOfNotNull(seen, path(root, seen).lastOrNull { it.isTouchable() }).distinct()
    }

    /** The best names first. When nothing is unique, the last resort is a number among the equal ones. */
    fun of(root: UiNode, node: UiNode): List<Target> {
        val role = role(node)
        val named = Matcher.names(node, role).map { Matcher.normalize(it) }.filter { it.isGoodName() }.distinct().map { Target(role, it) }
        val ids = Matcher.names(node, Role.TEST_ID).takeLast(1).map { Target(Role.TEST_ID, it) }
        val byContent = texts(node).map { Target(role, has = listOf(it)) }
        val rows = Matcher.items(root)
        val holders = path(root, node).dropLast(1).asReversed().asSequence().flatMap { holdersOf(it, rows) }
        val inside = holders.flatMap { holder -> (named + Target(role)).asSequence().map { it.copy(inside = holder) } }
        // A card is a button named by everything written on it, and one line of that is easier to keep right.
        val isCard = node.text.isBlank() && node.description.isBlank() && byContent.size > 1
        val own = if (isCard) byContent + ids + named else named + ids + byContent
        val good = (own.asSequence() + inside)
            .filter { Matcher.find(root, it).singleOrNull() === node }.take(LIMIT).toList()
        return good.ifEmpty { listOfNotNull(beside(root, node, named.firstOrNull() ?: Target(role)), (named + Target(role)).firstNotNullOfOrNull { numbered(root, node, it) }) }
    }

    /** By the closest text on the same line: a switch often has its caption apart. */
    private fun beside(root: UiNode, node: UiNode, target: Target): Target? {
        val captions = ArrayList<UiNode>()
        root.walk { if (it !== node && it.visible && !it.editable && Matcher.names(it, Role.TEXT).any { name -> Matcher.normalize(name).isGoodName() }) captions.add(it) }
        fun far(it: UiNode) = Math.abs(it.bounds.centerX - node.bounds.centerX) + Math.abs(it.bounds.centerY - node.bounds.centerY)
        return captions.sortedBy { far(it) }.map { target.copy(near = Target(Role.TEXT, Matcher.normalize(Matcher.names(it, Role.TEXT).first()))) }
            .firstOrNull { Matcher.find(root, it).singleOrNull() === node }
    }

    private fun numbered(root: UiNode, node: UiNode, target: Target): Target? =
        Matcher.find(root, target).indexOfFirst { it === node }.takeIf { it >= 0 }?.let { target.copy(index = it) }

    private fun role(node: UiNode) = when {
        node.editable -> Role.FIELD
        Matcher.isNamedCheckbox(node) -> Role.CHECKBOX
        node.checkable -> Role.SWITCH
        Matcher.isButton(node) -> Role.BUTTON
        node.text.isNotBlank() -> Role.TEXT
        node.description.isNotBlank() -> Role.ICON
        else -> Role.TEST_ID
    }

    private fun holdersOf(holder: UiNode, rows: Set<UiNode>): Sequence<Target> = sequence {
        if (holder.pane.isNotBlank()) yield(Target(Role.SHEET, Matcher.normalize(holder.pane)))
        val role = if (holder in rows) Role.ITEM else if (Matcher.isButton(holder)) Role.BUTTON else return@sequence
        for (text in texts(holder)) yield(Target(role, has = listOf(text)))
    }

    private fun texts(node: UiNode): List<Target> {
        val texts = LinkedHashSet<String>()
        node.walk { if (it !== node && it.visible && !it.editable) texts.addAll(Matcher.names(it, Role.TEXT).map(Matcher::normalize)) }
        return texts.filter { it.isGoodName() }.map { Target(Role.TEXT, it) }
    }

    private fun path(root: UiNode, node: UiNode): List<UiNode> {
        if (root === node) return listOf(root)
        val next = root.children.firstOrNull { it === node || it.hasDescendant(node) } ?: return emptyList()
        return listOf(root) + path(next, node)
    }

    private fun UiNode.isTouchable() = editable || checkable || Matcher.isButton(this)

    private fun String.isGoodName() = isNotEmpty() && length <= LONGEST_NAME
}
