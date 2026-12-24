package dev.rocket.agent

/** What the commands need from the device. The real one is AndroidScreen, tests use a fake. */
interface Screen {
    /** A fresh picture of the active window, or null while there is none. */
    fun read(): UiNode?
    /** Current state of one element straight from the app, or null when it is gone. */
    fun refresh(node: UiNode): UiNode?
    /** True when another window, such as a keyboard or a dialog, lies over the point. */
    fun isUnderAnotherWindow(x: Int, y: Int): Boolean
    fun press(x: Int, y: Int): Boolean
    fun release(x: Int, y: Int): Boolean
    fun cancelPress(x: Int, y: Int)
    fun setText(node: UiNode, value: String): Boolean
    /** Two fingers on both sides of a point: each goes from one distance to another. */
    fun pinch(x: Int, y: Int, from: Pair<Int, Int>, to: Pair<Int, Int>, durationMs: Long): Sent
    /** Drags a finger, rests for holdMs at the end and lifts it. */
    fun drag(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMs: Long, holdMs: Long): Sent
    /** Presses keys for the text at the end of the field. Refused when the keyboard has no such letters. */
    fun typeKeys(text: String): Sent
    fun pressKey(key: String): Sent
    fun isKeyboardOpen(): Boolean
    /** True when the cursor is in a field, so a keyboard is open or about to open. */
    fun isFieldFocused(): Boolean
    fun currentApp(): String
    fun getClipboard(): String
    fun setClipboard(text: String)
    /** The element, or the whole screen, in full size: tests look at its colors. */
    fun picture(node: UiNode?): ByteArray?
    /** The whole screen, small and quick. */
    fun preview(): ByteArray?
    /** The notifications of the app, or null while Android has not connected us to them. */
    fun notifications(app: String): List<Note>?
    /** What a person has done with the phone since the last question. The first question starts the watching, false ends it. */
    fun touches(watch: Boolean): List<Act>
    fun nowMs(): Long
    fun sleepMs(ms: Long)
}

/** A notification of the app. Opening it is false when a tap on it does nothing. */
class Note(val title: String, val text: String, val open: () -> Boolean)

/** UNKNOWN means that a part has reached the app, so the action must not be repeated blindly. */
enum class Sent { DONE, REFUSED, UNKNOWN }

class CommandError(
    val code: String,
    message: String,
    val similar: List<String> = emptyList(),
    val screen: List<String> = emptyList(),
    val actual: String? = null,
) : Exception(message)

class Stats {
    var reads = 0
    var nodes = 0
    var readNs = 0L
    var matchNs = 0L
}

/** Find, wait, act and check. Everything happens on the device within one command. */
class Commands(private val screen: Screen) {
    var stats = Stats()
        private set

    fun resetStats() { stats = Stats() }

    fun find(target: Target, timeoutMs: Long): UiNode = waitForOne(target, timeoutMs) { _, node -> node }

    /** The element that has stopped moving, together with the screen it was seen on. */
    private fun findOn(target: Target, timeoutMs: Long): Pair<UiNode, UiNode> {
        var seen: UiNode? = null
        startLooking()
        val node = waitForOne(target, timeoutMs) { root, node ->
            seen = root
            if (atRest(root, node) != null || isRestless()) node else blocked("moving")
        }
        return seen!! to node
    }

    /** A picture takes time, so it counts only when the element is still in its place afterwards. */
    fun <T> picture(target: Target, timeoutMs: Long, take: (UiNode) -> T): T {
        var picture: T? = null
        startLooking()
        waitForOne(target, timeoutMs) { _, node ->
            if (stays(node, FRAME_MS) == null && !isRestless()) return@waitForOne blocked("moving")
            picture = take(node)
            when {
                // A notification may slide over the element before or during the picture.
                screen.isUnderAnotherWindow(node.bounds.centerX, node.bounds.centerY) -> blocked("covered")
                screen.refresh(node)?.bounds == node.bounds || isRestless() -> node
                else -> blocked("moving")
            }
        }
        return picture!!
    }

    /** The elements at a point of the screen, each with the ways to find it. */
    fun inspect(x: Int, y: Int): List<Pair<UiNode, List<Target>>> {
        val root = readBefore(screen.nowMs() + WINDOW_CHANGE_MS)
        return Locators.at(root, x, y).map { it to Locators.of(root, it) }
    }

    fun findAll(target: Target): List<UiNode> = match(readBefore(screen.nowMs() + WINDOW_CHANGE_MS), target)

    /** The same, but only when neither the texts nor the places change any more. */
    fun readAll(target: Target, timeoutMs: Long): List<UiNode> {
        val deadline = screen.nowMs() + maxOf(timeoutMs, 2 * CREEP_MS)
        var before: List<Pair<String, Bounds>>? = null
        var since = 0L
        while (true) {
            val nodes = findAll(target)
            val now = nodes.map { Matcher.innerText(it) to it.bounds }
            if (now != before) since = screen.nowMs()
            else if (screen.nowMs() - since >= CREEP_MS) return nodes
            before = now
            if (screen.nowMs() >= deadline) throw CommandError("moving", "${describe(target)} did not stop in $timeoutMs ms", screen = snapshot())
            screen.sleepMs(FRAME_MS)
        }
    }

    /** Waits like a check, but a missing element is an answer here and not a failure. */
    fun appears(target: Target, timeoutMs: Long): Boolean = try {
        check(target, State.VISIBLE, timeoutMs)
        true
    } catch (error: CommandError) {
        when (error.code) {
            "not_found" -> false
            // Between two pages there is no window for a moment.
            "no_screen" -> findAll(target).isNotEmpty()
            else -> throw error
        }
    }

    fun tap(target: Target, timeoutMs: Long, times: Int = 1, holdMs: Long = 0): UiNode {
        startLooking()
        wasHeldBack = false
        layer = emptyList()
        val deadline = screen.nowMs() + timeoutMs
        val node = waitForOne(target, timeoutMs) { root, node ->
            readyToTap(root, node, deadline)?.let { if (press(target, it)) it else blocked("moving") }
        }
        val x = node.bounds.centerX
        val y = node.bounds.centerY
        if (holdMs > 0) screen.sleepMs(holdMs)
        // Sent once and never repeated: a lost answer must not press "Pay" twice.
        var confirmed = screen.release(x, y)
        isWebBlank = false
        repeat(times - 1) {
            screen.sleepMs(BETWEEN_TAPS_MS)
            confirmed = confirmed && screen.press(x, y) && screen.release(x, y)
        }
        if (!confirmed) {
            throw CommandError("not_confirmed", "Android did not confirm the touch on ${describe(target)}, its result is unknown")
        }
        return node
    }

    fun type(target: Target, text: String, timeoutMs: Long) {
        tap(target, timeoutMs)
        confirm(screen.typeKeys(text), "not_typable", "The keyboard has no keys for this text")
    }

    fun setChecked(target: Target, checked: Boolean, timeoutMs: Long) {
        val deadline = screen.nowMs() + timeoutMs
        val node = find(target, timeoutMs)
        if (!node.checkable) throw notCheckable(target)
        if (node.checked == checked) return
        tap(target, left(deadline))
        check(target, if (checked) State.CHECKED else State.UNCHECKED, left(deadline))
    }

    /** Throws the content and waits until it comes to rest. */
    fun swipe(target: Target?, direction: Direction, distance: Double, durationMs: Long, timeoutMs: Long) {
        val (root, node) = if (target != null) findOn(target, timeoutMs) else (read() ?: throw noScreen()).let { it to null }
        val way = direction.opposite
        val list = if (node != null) Matcher.scrollAround(root, node, way) else Matcher.mainScroll(root, way = way)
        drag(root, node ?: list ?: root, (node ?: root).bounds, direction, distance, durationMs, 0)
        val moving = list ?: node ?: return
        settle(moving, screen.nowMs() + MAX_FLING_MS)?.let { waitSpringBack(it, moving, way) }
    }

    /** Moves two fingers apart or together so that the distance between them changes that many times. */
    fun pinch(target: Target?, scale: Double, durationMs: Long, timeoutMs: Long) {
        if (scale !in 0.1..10.0 || scale == 1.0) throw CommandError("bad_scale", "The scale must be from 0.1 to 10 and not 1, got $scale")
        val (root, node) = if (target != null) findOn(target, timeoutMs) else readBefore(screen.nowMs() + timeoutMs).let { it to it }
        val area = aboveKeyboard(node.bounds)
        fun reach(part: Double, side: Int) = ((area.right - area.left) * part * side).toInt() to ((area.bottom - area.top) * part).toInt()
        val small = PINCH / maxOf(scale, 1 / scale)
        val (from, to) = if (scale > 1) small to PINCH else PINCH to small
        // A button over the content would take a finger, so the other diagonal is tried too.
        val side = listOf(-1, 1).firstOrNull { side ->
            val (dx, dy) = reach(from, side)
            listOf(-1, 1).all { Matcher.coveredBy(root, node, area.centerX + dx * it, area.centerY + dy * it) == null }
        } ?: -1
        confirm(screen.pinch(area.centerX, area.centerY, reach(from, side), reach(to, side), durationMs), "not_injected", "Android rejected the pinch")
    }

    /** Waits until the main list stops moving, also when the app moves it itself. */
    fun waitStill(timeoutMs: Long) {
        val deadline = screen.nowMs() + timeoutMs
        settle(Matcher.mainScroll(readBefore(deadline)) ?: return, deadline)
        if (screen.nowMs() >= deadline) throw CommandError("still_moving", "The list did not stop in $timeoutMs ms")
    }

    /** Moves the content without a fling. Returns false when nothing moved: the list has ended. */
    fun scroll(target: Target?, direction: Direction, distance: Double, timeoutMs: Long): Boolean {
        val deadline = screen.nowMs() + timeoutMs
        val (root, area) = if (target == null) scrollArea(deadline, direction) ?: return false else {
            findOn(target, timeoutMs).let { (root, node) -> root to (Matcher.scrollIn(node, direction) ?: node) }
        }
        val next = scrollOnce(root, area, direction, distance, deadline) ?: scrollLoaded(direction, distance, deadline, mustStay = true) { now ->
            if (target == null) Matcher.mainScroll(now, way = direction) else match(now, target).singleOrNull()?.let { Matcher.scrollIn(it, direction) ?: it }
        }
        return next != null
    }

    /** Scrolls the main list, or the one inside the element, until there is nothing more to show. */
    fun scrollToEnd(target: Target?, direction: Direction, timeoutMs: Long) {
        val deadline = screen.nowMs() + timeoutMs
        var (root, list) = if (target == null) scrollArea(deadline, direction) ?: return else {
            findOn(target, timeoutMs).let { (root, node) -> root to (Matcher.scrollIn(node, direction) ?: throw notScrollable(root)) }
        }
        fun again(root: UiNode) = Matcher.sameScroll(root, list, direction)?.let { Matcher.scrollIn(it, direction) }
            ?: (if (target == null) Matcher.mainScroll(root, way = direction) else match(root, target).firstNotNullOfOrNull { Matcher.scrollIn(it, direction) })
        while (true) {
            val next = scrollOnce(root, list, direction, FAST, deadline) ?: scrollLoaded(direction, FAST, deadline, mustStay = true, ::again)
            if (screen.nowMs() >= deadline) throw CommandError("endless", "The list did not end in $timeoutMs ms")
            root = next ?: return
            list = again(root) ?: throw notScrollable(root)
        }
    }

    /** Scrolls the main list until the element can be tapped: first one way to the end, then the other. */
    fun scrollTo(target: Target, direction: Direction, timeoutMs: Long) {
        val deadline = screen.nowMs() + timeoutMs
        var way = direction
        var ends = 0
        var nudges = 0
        var scrolled = false
        var root = read()
        while (true) {
            val hits = root?.let { match(it, target) } ?: emptyList()
            val area = root?.let { Matcher.mainScroll(it, target.inside, way) }
            val late = screen.nowMs() >= deadline
            if (root != null && hits.size == 1) {
                val list = area?.takeIf { it.hasDescendant(hits[0]) } ?: Matcher.scrollHolding(root, hits[0], way)
                if (list == null || nudges == MAX_NUDGES || late) return
                val side = hiddenSide(root, list, hits[0], direction, scrolled) ?: return
                nudges++
                root = scrollOnce(root, list, side, NUDGE, deadline) ?: return
                continue
            }
            if (hits.size > 1 || late || ends == 2) throw failure(target, timeoutMs, root, hits.size)
            if (root == null || area == null) {
                screen.sleepMs(POLL_MS)
                root = read()
                continue
            }
            scrolled = true
            val next = scrollOnce(root, area, way, SCROLL, deadline) ?: scrollLoaded(way, SCROLL, deadline, mustStay = false) { Matcher.mainScroll(it, target.inside, way) }
            if (next == null) {
                way = way.opposite
                ends++
            }
            root = next ?: read()
        }
    }

    /** The next page of a list may still be loading at its end: waits a little and tries once more. */
    private fun scrollLoaded(way: Direction, distance: Double, deadline: Long, mustStay: Boolean, list: (UiNode) -> UiNode?): UiNode? {
        screen.sleepMs(LOAD_MS)
        val limit = minOf(deadline, screen.nowMs() + MAX_SETTLE_MS)
        while (true) {
            val root = readBefore(deadline)
            list(root)?.let { return scrollOnce(root, it, way, distance, deadline) }
            if (screen.nowMs() >= limit) return if (mustStay) throw notScrollable(root) else null
            screen.sleepMs(POLL_MS)
        }
    }

    /** Where to scroll when the element is cut by the edge of the list or lies under a bar. */
    private fun hiddenSide(root: UiNode, area: UiNode, node: UiNode, way: Direction, scrolled: Boolean): Direction? {
        val sideways = way == Direction.LEFT || way == Direction.RIGHT
        val back = if (sideways) Direction.LEFT else Direction.UP
        val list = area.bounds
        val own = node.bounds
        val atStart = if (sideways) own.left <= list.left else own.top <= list.top
        val atEnd = if (sideways) own.right >= list.right else own.bottom >= list.bottom
        return when {
            // A page as big as the list cannot be shown better.
            atEnd && !atStart -> back.opposite
            // An untouched list that does not tell where it ends may be at the start: pulling it would refresh the page.
            atStart && !atEnd && (scrolled || area.more != null) -> back
            Matcher.coveredBy(root, node) == null -> null
            if (sideways) own.centerX > list.centerX else own.centerY > list.centerY -> back.opposite
            else -> back
        }
    }

    /** Returns null when the page is shown as a whole. It may only be loading yet, so it has to stay so for a while. */
    private fun scrollArea(deadline: Long, way: Direction): Pair<UiNode, UiNode>? {
        var changedAt = screen.nowMs()
        var before: List<Any>? = null
        while (true) {
            val root = read()
            root?.let { Matcher.mainScroll(it, way = way) }?.let { return root to it }
            val now = root?.takeIf { Matcher.fitsWhole(it, way) }?.let { picture(it) }
            if (now == null || now != before) changedAt = screen.nowMs()
            before = now
            val isLate = screen.nowMs() >= deadline
            if (now != null && (isLate || screen.nowMs() - changedAt >= MAX_SETTLE_MS)) return null
            if (isLate) throw notScrollable(root)
            screen.sleepMs(POLL_MS)
        }
    }

    private fun notScrollable(root: UiNode?) =
        CommandError("not_scrollable", "There is nothing to scroll", screen = root?.let { Matcher.describe(it) } ?: emptyList())

    /** Returns the new screen, or null when nothing moved. The list is not touched when it is already at that end. */
    private fun scrollOnce(root: UiNode, area: UiNode, direction: Direction, distance: Double, deadline: Long): UiNode? {
        val list = Matcher.scrollAround(root, area, direction) ?: root
        if (list.hasEnded(direction)) return null
        // The finger goes against the content: to see what is below, it moves up.
        drag(root, area, area.bounds, direction.opposite, distance, SCROLL_MS, HOLD_MS)
        val now = settle(list, minOf(deadline, screen.nowMs() + MAX_SETTLE_MS), mustStay = list.scrollable) ?: throw noScreen()
        waitSpringBack(now, list, direction)
        // Only the list counts: a clock or a banner beside it changes by itself.
        val after = Matcher.sameScroll(now, list, direction)
        val moved = if (after != null) picture(after) != picture(list) else picture(now) != picture(root)
        return if (moved) now else null
    }

    /** A list pulled past its end springs back without telling, and a touch at that time only stops the spring. */
    private fun waitSpringBack(root: UiNode, list: UiNode, way: Direction) {
        val now = Matcher.sameScroll(root, list, way)
        if (now?.more == null || now.hasEnded(way)) screen.sleepMs(SPRING_MS)
    }

    /**
     * Waits until the list rests. One row is watched, because reading the whole screen is slow. While an app redraws
     * itself, a look can miss the whole list: for a list that must stay it is neither rest nor the end.
     */
    private fun settle(list: UiNode, limit: Long, mustStay: Boolean = false): UiNode? {
        var before: List<Any>? = null
        while (true) {
            val root = read()
            if (root != null && (!mustStay || Matcher.scrollIn(root) != null)) {
                val now = Matcher.sameScroll(root, list) ?: root
                val row = Matcher.rowOf(now, list.bounds)
                if (row != null && isStill(row)) return root
                val seen = if (row == null) picture(now) else null
                if (seen != null && seen == before) return root
                before = seen
            }
            if (screen.nowMs() >= limit) return root
            screen.sleepMs(if (before == null) POLL_MS else LOOK_AGAIN_MS)
        }
    }

    private fun isStill(row: UiNode): Boolean {
        repeat(STILL_LOOKS) {
            screen.sleepMs(SETTLE_MS)
            if (screen.refresh(row)?.bounds != row.bounds) return false
        }
        return true
    }

    private fun places(root: UiNode): Set<Bounds> {
        val seen = HashSet<Bounds>()
        root.walk { if (it.visible) seen.add(it.bounds) }
        return seen
    }

    private fun picture(root: UiNode): List<Any> {
        val seen = ArrayList<Any>()
        root.walk { if (it.visible) { seen.add(it.bounds); seen.add(it.text); seen.add(it.description) } }
        return seen
    }

    private fun drag(root: UiNode, touched: UiNode, bounds: Bounds, direction: Direction, distance: Double, durationMs: Long, holdMs: Long) {
        val area = aboveKeyboard(bounds)
        val width = area.right - area.left
        val height = area.bottom - area.top
        val sideways = direction == Direction.LEFT || direction == Direction.RIGHT
        val sign = if (direction == Direction.UP || direction == Direction.LEFT) 1 else -1
        val half = distance.coerceIn(0.05, 0.9) / 2
        fun point(along: Double, across: Double): Pair<Int, Int> {
            val x = if (sideways) along * sign else across
            val y = if (sideways) across else along * sign
            return area.centerX + (width * x).toInt() to area.centerY + (height * y).toInt()
        }
        // A button or a bar that lies over the list would take the finger, so it starts beside or nearer to the middle.
        val starts = generateSequence(half) { it - 0.05 }.takeWhile { it == half || it >= 0.1 }
            .flatMap { along -> sequenceOf(0.0, -0.25, 0.25).map { point(along, it) to it } }
        val (start, across) = starts.firstOrNull { (at, _) -> Matcher.coveredBy(root, touched, at.first, at.second) == null }
            ?: (point(half, 0.0) to 0.0)
        val end = point(-half, across)
        confirm(screen.drag(start.first, start.second, end.first, end.second, durationMs, holdMs), "not_injected", "Android rejected the swipe")
    }

    private fun aboveKeyboard(area: Bounds): Bounds {
        val step = maxOf(1, (area.bottom - area.top) / 20)
        var bottom = area.bottom
        while (bottom - step > area.top && screen.isUnderAnotherWindow(area.centerX, bottom - 1)) bottom -= step
        return area.copy(bottom = bottom)
    }

    fun pressKey(key: String) {
        val before = if (key == "back") read() else null
        send(key)
        if (before != null) waitClosed(before)
    }

    private fun send(key: String) {
        isWebBlank = false
        confirm(screen.pressKey(key), "not_injected", "Android rejected the key $key")
    }

    /** The old page takes touches while it closes, and a touch at that time keeps it open. */
    private fun waitClosed(page: UiNode) {
        val old = places(page)
        val limit = screen.nowMs() + CLOSING_MS
        var last: List<Any>? = null
        while (screen.nowMs() < limit) {
            screen.sleepMs(LOOK_AGAIN_MS)
            val root = look() ?: continue
            val now = picture(root)
            // A timer changes the old page too, and a new page may show through it, but only a closed one leaves its places.
            if (now == last && !places(root).containsAll(old)) return
            last = now
        }
    }

    private fun confirm(sent: Sent, code: String, message: String) {
        if (sent == Sent.REFUSED) throw CommandError(code, message)
        if (sent == Sent.UNKNOWN) throw CommandError("not_confirmed", "Android did not confirm the action, its result is unknown")
    }

    fun hideKeyboard(timeoutMs: Long) {
        val opened = screen.nowMs() + KEYBOARD_OPENS_MS
        while (!screen.isKeyboardOpen()) {
            if (!screen.isFieldFocused() || screen.nowMs() >= opened) return
            screen.sleepMs(POLL_MS)
        }
        send("back")
        val deadline = screen.nowMs() + timeoutMs
        while (screen.isKeyboardOpen()) {
            if (screen.nowMs() >= deadline) throw CommandError("keyboard_open", "The keyboard did not close")
            screen.sleepMs(POLL_MS)
        }
    }

    private fun left(deadline: Long) = maxOf(0, deadline - screen.nowMs())

    private var wasHeldBack = false

    private fun press(target: Target, node: UiNode): Boolean {
        val x = node.bounds.centerX
        val y = node.bounds.centerY
        val started = screen.nowMs()
        if (!screen.press(x, y)) {
            screen.cancelPress(x, y)
            throw CommandError("not_injected", "Android rejected the touch on ${describe(target)}")
        }
        // Android holds the touch back while a window is animated, and the window may drop it afterwards.
        val heldBack = screen.nowMs() - started >= HELD_BACK_MS
        if (isUnderFinger(target, node, x, y)) {
            val long = screen.nowMs() - started >= LONG_PRESS_MS
            if (!heldBack && !long || wasHeldBack) return true
            wasHeldBack = true
        }
        screen.cancelPress(x, y)
        return false
    }

    private fun isUnderFinger(target: Target, node: UiNode, x: Int, y: Int): Boolean {
        val now = screen.refresh(node) ?: return false
        val sameName = target.role == Role.TEST_ID || (now.text == node.text && now.description == node.description)
        return sameName && now.enabled && now.bounds.contains(x, y) && !screen.isUnderAnotherWindow(x, y)
    }

    fun fill(target: Target, value: String, timeoutMs: Long) {
        val deadline = screen.nowMs() + timeoutMs
        val node = waitForOne(target, timeoutMs) { _, node -> if (node.enabled) node else blocked("disabled") }
        if (!screen.setText(node, value)) {
            throw CommandError("not_editable", "${describe(target)} did not accept the text")
        }
        while (true) {
            val now = screen.refresh(node)
            if (now != null && accepted(now, value)) return
            if (screen.nowMs() >= deadline) {
                throw CommandError("not_applied", "${describe(target)} shows \"${now?.text ?: ""}\" after the text was entered")
            }
            screen.sleepMs(POLL_MS)
        }
    }

    fun check(target: Target, state: State, timeoutMs: Long, text: String = "", count: Int = 0) {
        val deadline = screen.nowMs() + timeoutMs
        while (true) {
            val root = read()
            val hits = if (root == null) emptyList() else match(root, target)
            if (root != null && holds(state, hits, text, count)) return
            if (screen.nowMs() >= deadline) throw mismatch(target, state, timeoutMs, root, hits)
            screen.sleepMs(POLL_MS)
        }
    }

    private fun holds(state: State, hits: List<UiNode>, text: String, count: Int): Boolean = when (state) {
        // A check needs at least one match: a screen title and its tab often share a text.
        State.VISIBLE -> hits.isNotEmpty()
        State.HIDDEN -> hits.isEmpty()
        State.COUNT -> hits.size == count
        else -> hits.size == 1 && when (state) {
            State.ENABLED -> hits[0].enabled
            State.DISABLED -> !hits[0].enabled
            State.VALID -> !hits[0].invalid
            State.INVALID -> hits[0].invalid
            State.CHECKED -> hits[0].checkable && hits[0].checked
            State.UNCHECKED -> hits[0].checkable && !hits[0].checked
            State.TEXT -> Matcher.innerText(hits[0]) == Matcher.normalize(text)
            State.CONTAINS_TEXT -> Matcher.innerText(hits[0]).contains(Matcher.normalize(text), ignoreCase = true)
            else -> hits[0].text == text
        }
    }

    private fun mismatch(target: Target, state: State, timeoutMs: Long, root: UiNode?, hits: List<UiNode>): CommandError {
        if (root == null) return noScreen()
        val lines = Matcher.describe(root)
        val actual = when (state) {
            State.HIDDEN -> return CommandError("still_visible", "${describe(target)} is still visible after $timeoutMs ms", screen = lines)
            State.COUNT -> hits.size.toString()
            else -> {
                val node = hits.singleOrNull() ?: return failure(target, timeoutMs, root, hits.size)
                if ((state == State.CHECKED || state == State.UNCHECKED) && !node.checkable) return notCheckable(target)
                when (state) {
                    State.ENABLED, State.DISABLED -> if (node.enabled) "enabled" else "disabled"
                    State.VALID, State.INVALID -> if (node.invalid) "invalid" else "valid"
                    State.CHECKED, State.UNCHECKED -> if (node.checked) "checked" else "unchecked"
                    State.VALUE -> if (node.password) "******" else node.text
                    else -> Matcher.innerText(node)
                }
            }
        }
        return CommandError("wrong_state", "${describe(target)} is not ${state.name.lowercase()}: $actual", screen = lines, actual = actual)
    }

    private fun notCheckable(target: Target) = CommandError("not_checkable", "${describe(target)} cannot be checked")

    private fun noScreen() = CommandError("no_screen", "There is no active window")

    fun notifications(app: String): List<Note> {
        val deadline = screen.nowMs() + LISTENER_MS
        while (true) {
            screen.notifications(app)?.let { return it }
            if (screen.nowMs() >= deadline) throw CommandError("notifications_failed", "Android does not show the notifications to the agent")
            screen.sleepMs(POLL_MS)
        }
    }

    /** Waits for a notification with this text in its title or below it. */
    fun notification(app: String, text: String, timeoutMs: Long): Note {
        val deadline = screen.nowMs() + timeoutMs
        val wanted = Matcher.normalize(text)
        while (true) {
            val notes = notifications(app)
            val found = notes.filter { note -> listOf(note.title, note.text).any { Matcher.normalize(it).contains(wanted, ignoreCase = true) } }
            // The newest of the same ones is what a person has just got.
            found.firstOrNull()?.let { return it }
            if (screen.nowMs() >= deadline) {
                throw CommandError("no_notification", "No notification with \"$text\" came in $timeoutMs ms", screen = notes.map { "${it.title}: ${it.text}" })
            }
            screen.sleepMs(LOOK_AGAIN_MS)
        }
    }

    fun openNotification(app: String, text: String, timeoutMs: Long) {
        isWebBlank = false
        if (!notification(app, text, timeoutMs).open()) throw CommandError("not_openable", "A tap on the notification with \"$text\" does nothing")
    }

    fun snapshot(): List<String> = Matcher.describe(read() ?: throw noScreen())

    private var reason = ""

    private fun blocked(why: String): UiNode? { reason = why; layer = emptyList(); return null }

    private fun waitForOne(target: Target, timeoutMs: Long, ready: (UiNode, UiNode) -> UiNode?): UiNode {
        val deadline = screen.nowMs() + timeoutMs
        while (true) {
            val root = read()
            var count = 0
            if (root != null) {
                val hits = match(root, target)
                count = hits.size
                if (count == 1) ready(root, hits[0])?.let { return it } else layer = emptyList()
            }
            if (screen.nowMs() >= deadline) throw failure(target, timeoutMs, root, count)
            screen.sleepMs(POLL_MS)
        }
    }

    private var hasMoved = false
    private var lookingSince = 0L

    private fun startLooking() {
        hasMoved = false
        lookingSince = screen.nowMs()
    }

    /** A clock or a carousel never rests, so after a while it is taken as it is. */
    private fun isRestless() = screen.nowMs() - lookingSince >= RESTLESS_MS

    /**
     * Two equal frames are enough for a thing that was not seen moving. A form slides in on a spring: near the end it
     * pauses, creeps by a pixel and still swallows the touch, so in a form and after a movement the look is longer.
     */
    private fun atRest(root: UiNode, node: UiNode): UiNode? {
        val creeps = hasMoved || Matcher.isNearForm(root, node)
        return stays(node, if (creeps && !isRestless()) CREEP_MS else FRAME_MS)
    }

    private fun stays(node: UiNode, forMs: Long): UiNode? {
        val end = screen.nowMs() + forMs
        while (true) {
            screen.sleepMs(FRAME_MS)
            val again = screen.refresh(node)?.takeIf { it.bounds == node.bounds }
            if (again == null) hasMoved = true
            if (again == null || screen.nowMs() >= end) return again
        }
    }

    private fun readyToTap(root: UiNode, node: UiNode, deadline: Long): UiNode? {
        if (!node.enabled) return blocked("disabled")
        val again = atRest(root, node) ?: return blocked("moving")
        if (!again.enabled) return blocked("disabled")
        if (Matcher.coveredBy(root, node) != null) return blocked("covered")
        if (screen.isUnderAnotherWindow(node.bounds.centerX, node.bounds.centerY)) return blocked("covered")
        if (isLayerLeaving(root, node, deadline)) {
            reason = "covered"
            return null
        }
        return node
    }

    private var layer = emptyList<Bounds>()
    private var stillSince = 0L

    /**
     * A closing form takes the touch while it leaves. A layer that stays still is part of the screen and lets it
     * through. When the time is up the tap is sent anyway: the layer may be a permanent one that keeps moving.
     */
    private fun isLayerLeaving(root: UiNode, node: UiNode, deadline: Long): Boolean {
        val layers = Matcher.layersOver(root, node)
        if (layers.isEmpty()) return false
        val now = screen.nowMs()
        val current = ArrayList<Bounds>()
        for (over in layers) over.walk { if (it.visible) current.add(it.bounds) }
        if (current != layer) stillSince = now
        layer = current
        return now - stillSince < STILL_MS && now < deadline
    }

    private fun failure(target: Target, timeoutMs: Long, root: UiNode?, count: Int): CommandError {
        if (root == null) return noScreen()
        val lines = Matcher.describe(root)
        return when {
            count == 0 -> CommandError("not_found", "${describe(target)} was not found in $timeoutMs ms",
                Matcher.similar(root, target), lines)
            count > 1 -> CommandError("ambiguous", "${describe(target)} matches $count elements", screen = lines)
            else -> CommandError(reason, "${describe(target)} is $reason after $timeoutMs ms", screen = lines)
        }
    }

    private fun accepted(node: UiNode, value: String): Boolean =
        if (node.password) node.text.isEmpty() || node.text.length == value.length else node.text == value

    private fun readBefore(deadline: Long): UiNode {
        while (true) {
            read()?.let { return it }
            if (screen.nowMs() >= deadline) throw noScreen()
            screen.sleepMs(POLL_MS)
        }
    }

    private var isWebBlank = false

    /** A web page builds its elements only after the first look at it, so an empty one is looked at again. */
    private fun read(): UiNode? {
        val limit = screen.nowMs() + WEB_BUILDS_MS
        while (true) {
            val root = look()
            val isBlank = root != null && Matcher.hasBlankWeb(root)
            if (!isBlank) isWebBlank = false
            if (!isBlank || isWebBlank) return root
            // A page that stays empty is waited for only once.
            if (screen.nowMs() >= limit) isWebBlank = true else screen.sleepMs(POLL_MS)
        }
    }

    private fun look(): UiNode? {
        val start = System.nanoTime()
        val root = screen.read()
        stats.readNs += System.nanoTime() - start
        stats.reads++
        var nodes = 0
        root?.walk { nodes++ }
        stats.nodes = nodes
        return root
    }

    private fun match(root: UiNode, target: Target): List<UiNode> {
        val start = System.nanoTime()
        return Matcher.find(root, target).also { stats.matchNs += System.nanoTime() - start }
    }

    private fun describe(target: Target): String =
        if (target.role == Role.EITHER) target.any.joinToString(" or ") { describe(it) } else "${target.role.wire}(${target.name?.let { "\"$it\"" } ?: ""})"

    companion object {
        const val POLL_MS = 10L
        const val FRAME_MS = 17L
        const val CREEP_MS = 150L
        const val RESTLESS_MS = 1500L
        const val HELD_BACK_MS = 80L
        const val LONG_PRESS_MS = 300L
        const val STILL_MS = 800L
        const val BETWEEN_TAPS_MS = 60L
        const val SCROLL_MS = 250L
        const val HOLD_MS = 150L
        const val SETTLE_MS = 30L
        const val STILL_LOOKS = 2
        const val MAX_FLING_MS = 5000L
        const val MAX_SETTLE_MS = 1500L
        const val LOAD_MS = 700L
        const val SPRING_MS = 300L
        const val WINDOW_CHANGE_MS = 2000L
        const val CLOSING_MS = 1500L
        const val LOOK_AGAIN_MS = 100L
        const val LISTENER_MS = 5000L
        const val WEB_BUILDS_MS = 1000L
        const val KEYBOARD_OPENS_MS = 500L
        const val SCROLL = 0.7
        const val FAST = 0.8
        const val NUDGE = 0.25
        const val PINCH = 0.35
        const val MAX_NUDGES = 3
    }
}

enum class State {
    VISIBLE, HIDDEN, ENABLED, DISABLED, VALID, INVALID, CHECKED, UNCHECKED, TEXT, CONTAINS_TEXT, VALUE, COUNT;

    companion object {
        fun of(wire: String): State =
            values().firstOrNull { it.name.lowercase() == wire } ?: throw IllegalArgumentException("Unknown state: $wire")
    }
}
