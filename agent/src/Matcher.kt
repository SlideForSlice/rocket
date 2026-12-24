package dev.rocket.agent

/** Finds elements the way a person names them: a button by its caption, a field by its label. */
object Matcher {
    private val spaces = Regex("\\s+")
    private val scrollClass = Regex("Scroll|Recycler|ListView|GridView")

    fun normalize(value: String) = value.trim().replace(spaces, " ")

    fun find(root: UiNode, target: Target): List<UiNode> {
        val scopes = target.inside?.let { find(root, it) } ?: listOf(root)
        val items = when (target.role) {
            Role.ITEM -> items(root)
            Role.EITHER -> target.any.flatMapTo(HashSet()) { find(root, it) }
            else -> emptySet()
        }
        val hits = LinkedHashSet<UiNode>()
        for (scope in scopes) scope.walk { node ->
            val inScope = node !== scope || target.inside == null
            if (inScope && node.visible && !node.bounds.isEmpty && fits(node, target, items) &&
                target.has.all { part -> find(node, part).any { it !== node } }
            ) hits.add(node)
        }
        var found = hits.toList()
        // A clickable row and the button inside it can share a name: keep the innermost one.
        if (target.name != null || target.has.isNotEmpty() || target.near != null) found = innermost(found)
        target.near?.let { found = beside(scopes, find(root, it), found) }
        val index = target.index ?: return found
        return listOfNotNull(found.getOrNull(if (index < 0) found.size + index else index))
    }

    private fun innermost(nodes: Collection<UiNode>) = nodes.filter { node -> nodes.none { it !== node && node.hasDescendant(it) } }

    /** Which of the found ones stand by an anchor: in a list every row has its own one. The order on the screen stays. */
    private fun beside(scopes: List<UiNode>, anchors: List<UiNode>, found: List<UiNode>): List<UiNode> {
        val good = scopes.flatMap { scope -> anchors.flatMap { nearest(scope, it, found) } }.toSet()
        return found.filter { it in good }
    }

    /** On the same line. What shares a group with the anchor goes first, then what is closer. */
    private fun nearest(scope: UiNode, anchor: UiNode, nodes: List<UiNode>): List<UiNode> {
        val line = nodes.filter { isApart(it, anchor) && isOneLine(it.bounds, anchor.bounds) }
        var group = emptyList<UiNode>()
        scope.walk { holder -> if (holder.hasDescendant(anchor)) line.filter { holder.hasDescendant(it) }.ifEmpty { null }?.let { group = it } }
        fun gap(node: UiNode) = maxOf(0, node.bounds.left - anchor.bounds.right, anchor.bounds.left - node.bounds.right)
        val least = group.minOfOrNull { gap(it) }
        return group.filter { gap(it) == least }
    }

    /** Not the anchor itself, not a part of it and not a row around it. */
    private fun isApart(node: UiNode, anchor: UiNode) = !anchor.hasDescendant(node) && !node.bounds.contains(anchor.bounds)

    private fun isOneLine(a: Bounds, b: Bounds) = a.centerY in b.top until b.bottom || b.centerY in a.top until a.bottom

    private fun fits(node: UiNode, target: Target, items: Set<UiNode>): Boolean {
        val wanted = target.name?.let { normalize(it) } ?: return isRole(node, target.role, items)
        if (target.role == Role.ITEM && node !in items) return false
        return names(node, target.role).any {
            if (target.exact) normalize(it) == wanted else normalize(it).contains(wanted, ignoreCase = true)
        }
    }

    private fun isRole(node: UiNode, role: Role, items: Set<UiNode>) = when (role) {
        Role.BUTTON -> isButton(node)
        Role.FIELD -> node.editable
        Role.SWITCH -> isSwitch(node)
        Role.CHECKBOX -> isCheckbox(node)
        Role.ITEM, Role.EITHER -> node in items
        else -> names(node, role).isNotEmpty()
    }

    /** Rows of every list: what lies right inside a scrollable area or inside its only wrapper. */
    internal fun items(root: UiNode): Set<UiNode> {
        val items = HashSet<UiNode>()
        root.walk { node ->
            if (node.scrollable) {
                val wrapper = node.children.singleOrNull()?.takeIf { !it.scrollable && !it.clickable && it.children.size > 1 }
                items.addAll(wrapper?.children ?: node.children)
            }
        }
        return items
    }

    /** What a person reads in the element. */
    fun innerText(node: UiNode) = when {
        node.password && node.text.isNotEmpty() -> "******"
        else -> normalize(listOf(node.text, node.description).firstOrNull { it.isNotBlank() } ?: childText(node))
    }

    /** The biggest area that scrolls this way: inside the holder when it has one, or on the whole screen. */
    fun mainScroll(root: UiNode, holder: Target? = null, way: Direction? = null): UiNode? =
        holder?.let { find(root, it).firstNotNullOfOrNull { node -> scrollIn(node, way) } } ?: scrollIn(root, way) ?: scrollIn(root)

    /** The biggest area that scrolls this way, the element itself or inside it. One that has more to show goes first. */
    fun scrollIn(node: UiNode, way: Direction? = null): UiNode? {
        val found = scrolls(node, way)
        val unfinished = found.filter { way == null || !it.hasEnded(way) }
        return unfinished.ifEmpty { found }.maxByOrNull { it.bounds.area }
    }

    /** The nearest area around the element that scrolls this way. */
    fun scrollHolding(root: UiNode, node: UiNode, way: Direction): UiNode? = scrolls(root, way).lastOrNull { it.hasDescendant(node) }

    /** The innermost area at the point that scrolls this way. */
    fun scrollAt(root: UiNode, x: Int, y: Int, way: Direction): UiNode? = scrolls(root, way).lastOrNull { it.bounds.contains(x, y) }

    /** The area that moves together with the element: inside it or the nearest one around it. */
    fun scrollAround(root: UiNode, node: UiNode, way: Direction): UiNode? =
        scrollIn(node, way) ?: scrollHolding(root, node, way)

    /** Whether the element lies in a sheet or a dialog, or behind it: the shade closes the sheet and waits for it too. */
    fun isNearForm(root: UiNode, node: UiNode): Boolean {
        var found = false
        root.walk { if (it.pane.isNotBlank() && it.visible && !it.bounds.within(node.bounds).isEmpty) found = true }
        return found
    }

    fun hasBlankWeb(root: UiNode): Boolean {
        var found = false
        root.walk { if (it.className == "android.webkit.WebView" && it.visible && it.children.isEmpty()) found = true }
        return found
    }

    /** The same area on a newer screen. */
    fun sameScroll(root: UiNode, old: UiNode, way: Direction? = null): UiNode? =
        if (old.scrollable) scrolls(root, way).firstOrNull { it.bounds == old.bounds } else null

    /** A page that could scroll but is shown as a whole: Android still tells what it is. A small list or a spinner says nothing. */
    fun fitsWhole(root: UiNode, way: Direction): Boolean {
        val isSideways = way == Direction.LEFT || way == Direction.RIGHT
        var found = false
        var isLoading = false
        root.walk {
            if (!it.visible || it.bounds.isEmpty) return@walk
            if ("ProgressBar" in it.className) isLoading = true
            val isPage = scrollClass in it.className && ("Horizontal" in it.className) == isSideways
            if (isPage && !it.scrollable && it.children.isNotEmpty() && it.bounds.area * 2 > root.bounds.area) found = true
        }
        return found && !isLoading
    }

    private fun scrolls(root: UiNode, way: Direction?): List<UiNode> {
        val found = ArrayList<UiNode>()
        root.walk { if (it.scrollable && it.visible && !it.bounds.isEmpty && (way == null || it.movesAlong(way))) found.add(it) }
        return found
    }

    /** An element without children near the middle of the area: by its place one can tell whether a list moves. */
    fun rowOf(list: UiNode, area: Bounds): UiNode? {
        var best: UiNode? = null
        fun away(node: UiNode) = Math.abs(node.bounds.centerX - area.centerX) + Math.abs(node.bounds.centerY - area.centerY)
        list.walk {
            val inside = it.visible && !it.bounds.isEmpty && area.contains(it.bounds) && it.bounds != area && it.children.isEmpty()
            if (inside && (best == null || away(it) < away(best!!))) best = it
        }
        return best
    }

    fun isButton(node: UiNode) = !node.editable && (node.className.endsWith("Button") || node.clickable)

    /** A web page names a checkbox but does not tell Android that it can be checked. */
    fun isNamedCheckbox(node: UiNode) = node.className.endsWith("CheckBox")

    /** What an app has drawn itself and gave no name to Android counts both as a checkbox and as a switch. */
    private fun isCheckbox(node: UiNode) = isNamedCheckbox(node) || node.checkable && !node.className.endsWith("Switch")

    private fun isSwitch(node: UiNode) = node.checkable && !isNamedCheckbox(node)

    internal fun names(node: UiNode, role: Role): List<String> = when (role) {
        Role.BUTTON -> if (isButton(node)) buttonNames(node) else emptyList()
        Role.FIELD -> if (node.editable) fieldNames(node) else emptyList()
        Role.TEXT -> if (node.editable) emptyList() else listOf(node.text, node.description).filter { it.isNotBlank() }
        Role.ICON -> listOf(node.description).filter { it.isNotBlank() }
        Role.TEST_ID -> if (node.resourceId.isEmpty()) emptyList()
            else listOf(node.resourceId, node.resourceId.substringAfter(":id/"))
        Role.SWITCH -> if (isSwitch(node)) buttonNames(node) else emptyList()
        Role.CHECKBOX -> if (isCheckbox(node)) buttonNames(node) else emptyList()
        Role.ITEM -> listOf(innerText(node)).filter { it.isNotBlank() }
        Role.SHEET -> listOf(node.pane).filter { it.isNotBlank() }
        Role.EITHER -> emptyList()
    }

    private fun buttonNames(node: UiNode): List<String> {
        val own = listOf(node.text, node.description).filter { it.isNotBlank() }
        // Compose and custom buttons keep the caption in a child element.
        return if (own.isNotEmpty()) own else listOf(childText(node)).filter { it.isNotBlank() }
    }

    fun fieldNames(node: UiNode): List<String> =
        listOf(node.label, node.hint, node.description, childText(node)).filter { it.isNotBlank() }

    private fun childText(node: UiNode): String {
        val parts = ArrayList<String>()
        for (child in node.children) child.walk {
            if (it.visible) {
                val part = if (it.text.isNotBlank() && !it.password) it.text else it.description
                if (part.isNotBlank()) parts.add(part)
            }
        }
        return parts.joinToString(" ")
    }

    /** Names on screen that look like the wanted one, best first. */
    fun similar(root: UiNode, target: Target, limit: Int = 3): List<String> {
        val wanted = normalize(target.name ?: return emptyList()).lowercase()
        val scored = LinkedHashMap<String, Double>()
        root.walk { node ->
            if (node.visible) for (raw in names(node, target.role)) {
                val name = normalize(raw)
                val score = similarity(wanted, name.lowercase())
                // The same name means that something else about the element is wrong.
                if (score >= 0.5 && name != normalize(target.name)) scored[name] = maxOf(score, scored[name] ?: 0.0)
            }
        }
        return scored.entries.sortedByDescending { it.value }.take(limit).map { it.key }
    }

    internal fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        if (b.contains(a) || a.contains(b)) return 0.9
        return 1.0 - distance(a, b).toDouble() / maxOf(a.length, b.length)
    }

    private fun distance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                val replace = previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(replace, previous[j] + 1, current[j - 1] + 1)
            }
            previous = current
        }
        return previous[b.length]
    }

    /** A clickable element drawn later over the target's center or another its point, or null when it is free. */
    fun coveredBy(root: UiNode, target: UiNode, x: Int = target.bounds.centerX, y: Int = target.bounds.centerY): UiNode? {
        var seen = false
        var cover: UiNode? = null
        root.walk { node ->
            if (node === target) seen = true
            else if (seen && node.visible && node.clickable && !target.hasDescendant(node) &&
                node.bounds.contains(x, y)
            ) cover = node
        }
        return cover
    }

    /** Elements drawn later over the target's center that reach outside it, such as a closing form. */
    fun layersOver(root: UiNode, target: UiNode): List<UiNode> {
        var seen = false
        val layers = ArrayList<UiNode>()
        root.walk { node ->
            if (node === target) seen = true
            else if (seen && node.visible && node.bounds.contains(target.bounds.centerX, target.bounds.centerY) &&
                !target.bounds.contains(node.bounds) && !target.hasDescendant(node)
            ) layers.add(node)
        }
        return layers
    }

    private fun touchableKind(node: UiNode) = if (isNamedCheckbox(node)) "checkbox" else if (node.checkable) "switch" else "button"

    /** The compact text picture of the screen that goes into errors and to AI. */
    fun describe(root: UiNode, limit: Int = 60): List<String> {
        val lines = ArrayList<String>()
        fun visit(node: UiNode, insideButton: Boolean) {
            if (lines.size >= limit) return
            var inButton = insideButton
            if (node.visible && !node.bounds.isEmpty) {
                val name = when {
                    node.editable -> fieldNames(node).firstOrNull()
                    isButton(node) -> buttonNames(node).firstOrNull()
                    else -> names(node, Role.TEXT).firstOrNull()
                }?.let { normalize(it) }
                when {
                    node.editable -> {
                        val value = if (node.password && node.text.isNotEmpty()) "******" else node.text
                        lines.add("field  \"${name ?: ""}\" = \"$value\"")
                        return
                    }
                    isButton(node) && name != null -> { lines.add("${touchableKind(node)} \"$name\""); inButton = true }
                    name != null && !insideButton -> lines.add("text   \"$name\"")
                }
            }
            for (child in node.children) visit(child, inButton)
        }
        visit(root, false)
        return lines
    }
}
