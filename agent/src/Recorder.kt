package dev.rocket.agent

/** The screen as a person saw it at some moment. */
class Seen(val root: UiNode, val app: String, val hasKeyboard: Boolean = false)

/** What lies over the app at a point: the keyboard, a system bar or another window. The id is the key or the button there. */
class Over(val isKeyboard: Boolean, val id: String)

/** What the recorder has to know about the phone. */
class Panel(val width: Int, val height: Int, val density: Float, val longPressMs: Long, val hasBackGesture: Boolean)

/** One action of a person. It becomes one line of a test. */
class Act(
    val kind: String,
    val app: String = "",
    val locators: List<Target> = emptyList(),
    val point: Pair<Int, Int>? = null,
    val direction: Direction? = null,
    val key: String? = null,
    val scale: Double? = null,
    /** The new value of a field, or null when it is a password. */
    val text: String? = null,
    /** The second touch right after the first one in the same place. */
    val again: Boolean = false,
    /** The element lies in a list, so a test can scroll to it. */
    val inList: Boolean = false,
)

/** Turns raw touches into actions. The screen is the one that was there before the app answered the touch. */
class Recorder(private val screen: () -> Seen?, private val over: (Int, Int) -> Over?, private val fresh: (UiNode) -> UiNode?) {
    private class Typing(val from: Seen, val now: MutableMap<UiNode, UiNode> = HashMap())

    private class Touch(val x: Int, val y: Int, val at: Long, val before: Seen?, val over: Over?) {
        var lastX = x
        var lastY = y
        var spread: Pair<Double, Double>? = null
        val dx get() = lastX - x
        val dy get() = lastY - y
    }

    private var acts = ArrayList<Act>()
    private var touch: Touch? = null
    private var typing: Typing? = null
    private var enterFrom: Seen? = null
    private val secrets = HashSet<List<String>>()
    private var lastTap: Touch? = null
    private var lastTapAt = 0L

    @Synchronized
    fun take(): List<Act> = acts.also { acts = ArrayList() }

    /** Nothing more will be touched: what was typed last has no next touch to come after. */
    @Synchronized
    fun finish(): List<Act> {
        readTyped(isSure = enterFrom == null)
        takeTyped()
        screen()?.let { takeEnter(it) }
        return take()
    }

    /** There is a new look at the screen. A page may close by itself after the last letter, so the text is read now too. */
    @Synchronized
    fun look() {
        screen()?.let { rememberSecrets(it) }
        if (touch == null) readTyped(isSure = false)
    }

    /** The fingers that are on the glass now. */
    @Synchronized
    fun move(fingers: List<Pair<Int, Int>>, at: Long, panel: Panel) {
        val now = touch
        if (fingers.isEmpty()) {
            touch = null
            if (now != null) lift(now, at, panel)
            return
        }
        val (x, y) = fingers[0]
        if (now == null) {
            touch = Touch(x, y, at, screen(), over(x, y))
            readTyped(isSure = enterFrom == null)
        }
        else if (now.spread == null) {
            now.lastX = x
            now.lastY = y
        }
        if (fingers.size == 2) touch?.let {
            val wide = Math.hypot((fingers[1].first - x).toDouble(), (fingers[1].second - y).toDouble())
            it.spread = (it.spread?.first ?: wide) to wide
        }
    }

    private fun lift(touch: Touch, at: Long, panel: Panel) {
        val before = touch.before ?: return
        rememberSecrets(before)
        val key = systemKey(touch, panel)
        // The shade and the lock screen show what is not a part of the app: messages, a PIN.
        if (key == null && before.app == SYSTEM) return
        if (key == null && touch.over?.isKeyboard == true) {
            if (typing?.let { keys(it.from) != keys(before) } == true) takeTyped()
            takeEnter(before)
            if (typing == null) typing = Typing(before)
            val name = touch.over.id.substringAfter(":id/")
            if (name in ENTER_KEYS) takeTyped()
            enterFrom = before.takeIf { name in ENTER_KEYS || name.isEmpty() }
            return
        }
        takeTyped()
        takeEnter(before)
        val slop = SLOP_DP * panel.density
        val isStill = Math.hypot(touch.dx.toDouble(), touch.dy.toDouble()) <= slop
        val spread = touch.spread
        val act = when {
            key != null -> Act("press", before.app, key = key)
            spread != null -> pinch(before, touch, spread) ?: return
            !isStill -> if (touch.over != null) return else swipe(before, touch)
            at - touch.at >= panel.longPressMs -> named("long_press", before, touch)
            else -> {
                val last = lastTap
                val near = last != null && touch.at - lastTapAt <= DOUBLE_TAP_MS &&
                    Math.hypot((touch.x - last.x).toDouble(), (touch.y - last.y).toDouble()) <= DOUBLE_TAP_DP * panel.density
                lastTap = if (near) null else touch
                lastTapAt = at
                named("tap", screen() ?: before, touch, again = near)
            }
        }
        if (act.kind != "tap") lastTap = null
        acts.add(act)
    }

    private fun systemKey(touch: Touch, panel: Panel): String? {
        SYSTEM_KEYS[touch.over?.id?.substringAfter(":id/")]?.let { return if (it == "back" && touch.before?.hasKeyboard == true) "hide_keyboard" else it }
        if (!panel.hasBackGesture || touch.spread != null) return null
        val edge = EDGE_DP * panel.density
        val far = GESTURE_DP * panel.density
        val fromSide = touch.x < edge && touch.dx > far || touch.x >= panel.width - edge && touch.dx < -far
        return when {
            touch.y >= panel.height - edge && touch.dy < -far && -touch.dy > Math.abs(touch.dx) -> "home"
            fromSide && Math.abs(touch.dx) > Math.abs(touch.dy) -> if (touch.over?.isKeyboard == true || touch.before?.hasKeyboard == true) "hide_keyboard" else "back"
            else -> null
        }
    }

    private fun named(kind: String, seen: Seen, touch: Touch, again: Boolean = false): Act {
        val point = touch.x to touch.y
        // The shade shows notifications of all apps.
        if (touch.over != null || seen.app == SYSTEM) return Act(kind, seen.app, point = point)
        val node = Locators.at(seen.root, touch.x, touch.y).lastOrNull() ?: return Act(kind, seen.app, point = point)
        // A container without a name is touched in its middle, and that is another place.
        val locators = Locators.of(seen.root, node).filter { it.role != Role.TEST_ID || it.name != null }
        val inList = Direction.values().any { Matcher.scrollHolding(seen.root, node, it) != null }
        return Act(kind, seen.app, locators, point, again = again, inList = inList)
    }

    private fun swipe(seen: Seen, touch: Touch): Act {
        val finger = when {
            Math.abs(touch.dx) > Math.abs(touch.dy) -> if (touch.dx > 0) Direction.RIGHT else Direction.LEFT
            else -> if (touch.dy > 0) Direction.DOWN else Direction.UP
        }
        val way = finger.opposite
        val list = Matcher.scrollAt(seen.root, touch.x, touch.y, way)
        val main = Matcher.mainScroll(seen.root, way = way)
        // A page may consist of several areas one inside another, and any big one of them moves it.
        val isMain = list != null && main != null && list.bounds.area * 2 > main.bounds.area
        // A page that is at its top has nothing to scroll: it is pulled to be refreshed.
        val isPulled = finger == Direction.DOWN && list?.hasEnded(way) == true
        if (list != null && isMain && !isPulled) return Act("scroll", seen.app, direction = way)
        val own = list?.takeIf { !isMain }?.let { Locators.of(seen.root, it) }.orEmpty().filter { it.index == null }
        val locators = own.ifEmpty { if (list == null) named("swipe", seen, touch).locators else emptyList() }
        return Act("swipe", seen.app, locators, touch.x to touch.y, finger)
    }

    private fun pinch(seen: Seen, touch: Touch, spread: Pair<Double, Double>): Act? {
        val scale = Math.round(spread.second / maxOf(1.0, spread.first) * 10) / 10.0
        if (scale in 0.8..1.2) return null
        return Act("pinch", seen.app, named("pinch", seen, touch).locators, touch.x to touch.y, scale = scale.coerceIn(0.1, 10.0))
    }

    /** Reads the fields themselves: the last look at the whole screen may be older than the last letter. */
    private fun readTyped(isSure: Boolean) {
        val typing = typing ?: return
        for (field in fields(typing.from.root)) {
            val now = fresh(field) ?: continue
            // A sent message leaves its field empty.
            if (isSure || now.text.isNotEmpty()) typing.now[field] = now
        }
    }

    private fun takeTyped() {
        val from = typing?.from ?: return
        for (field in fields(from.root)) {
            val now = typing?.now?.get(field) ?: continue
            if (now.text == field.text) continue
            val isSecret = isSecret(field) || isSecret(now)
            acts.add(Act("fill", from.app, Locators.of(from.root, field), field.bounds.centerX to field.bounds.centerY, text = now.text.takeIf { !isSecret }))
        }
        typing = null
    }

    /** The same key says "Next" and stays on the page with an open keyboard. There Enter would send the form. */
    private fun takeEnter(now: Seen) {
        val from = enterFrom ?: return
        enterFrom = null
        if (!now.hasKeyboard || keys(now).none { it in keys(from) }) acts.add(Act("press", from.app, key = "enter"))
    }

    /** An opened "eye" shows the password as a usual text, so a field that was a password once stays one. */
    private fun rememberSecrets(seen: Seen) { fields(seen.root).filter { it.secret }.mapTo(secrets) { place(it) } }

    private fun isSecret(field: UiNode) = field.secret || place(field) in secrets || key(field).any { PASSWORD in it }

    private fun place(field: UiNode) = key(field).ifEmpty { listOf(field.bounds.toString()) }

    private fun keys(seen: Seen) = fields(seen.root).map { key(it) }

    private fun key(field: UiNode) = (Matcher.fieldNames(field) + field.resourceId).filter { it.isNotBlank() }

    private fun fields(root: UiNode): List<UiNode> {
        val fields = ArrayList<UiNode>()
        root.walk { if (it.editable && it.visible) fields.add(it) }
        return fields
    }

    private companion object {
        val PASSWORD = Regex("passw|pwd|\\u043F\\u0430\\u0440\\u043E\\u043B|parol", RegexOption.IGNORE_CASE)
        const val SYSTEM = "com.android.systemui"
        const val SLOP_DP = 12
        const val EDGE_DP = 24
        const val GESTURE_DP = 32
        const val DOUBLE_TAP_MS = 300L
        const val DOUBLE_TAP_DP = 48
        val SYSTEM_KEYS = mapOf("back" to "back", "home" to "home", "home_button" to "home", "input_method_nav_back" to "hide_keyboard")
        val ENTER_KEYS = setOf("key_pos_ime_action")
    }
}

/** Follows the fingers in the raw events of a touchscreen. Linux repeats only what has changed. */
class Fingers {
    private class Slot(var x: Int = 0, var y: Int = 0, var isDown: Boolean = false)

    private val slots = sortedMapOf<Int, Slot>()
    private var current = 0

    /** Returns the fingers on the glass at the end of a frame, or null in the middle of it. */
    fun event(type: Int, code: Int, value: Int): List<Pair<Int, Int>>? {
        if (type == SYN) return if (code == 0) slots.values.filter { it.isDown }.map { it.x to it.y } else null
        if (type != ABS) return null
        if (code == SLOT) current = value
        val slot = slots.getOrPut(current) { Slot() }
        when (code) {
            X -> slot.x = value
            Y -> slot.y = value
            TRACKING -> slot.isDown = value != -1
        }
        return null
    }

    companion object {
        private const val SYN = 0
        private const val ABS = 3
        private const val SLOT = 47
        private const val X = 53
        private const val Y = 54
        private const val TRACKING = 57

        /** The touchscreens in the answer of `getevent -lp`: the path and the size in units of the sensor. */
        fun screens(listing: String): List<Triple<String, Int, Int>> = listing.split(Regex("(?m)^add device ")).mapNotNull { device ->
            val path = Regex("/dev/input/event\\d+").find(device)?.value
            val x = Regex("ABS_MT_POSITION_X .*?max (\\d+)").find(device)
            val y = Regex("ABS_MT_POSITION_Y .*?max (\\d+)").find(device)
            if (path == null || x == null || y == null || "INPUT_PROP_DIRECT" !in device) null
            else Triple(path, x.groupValues[1].toInt(), y.groupValues[1].toInt())
        }

        /** The sensor does not turn with the picture. The side is the rotation of the display, the size is the one after it. */
        fun onScreen(x: Double, y: Double, side: Int, width: Int, height: Int): Pair<Int, Int> {
            val (right, down) = when (side) { 1 -> y to 1 - x; 2 -> 1 - x to 1 - y; 3 -> 1 - y to x; else -> x to y }
            return (right * (width - 1)).toInt() to (down * (height - 1)).toInt()
        }
    }
}
