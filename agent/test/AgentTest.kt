package dev.rocket.agent

/** Runs on a computer, no phone needed: `./build.sh test`. */
class FakeScreen(var root: UiNode?) : Screen {
    var time = 0L
    var onTime: (Long) -> Unit = {}
    val taps = ArrayList<Pair<Int, Int>>()
    var presses = 0
    var cancels = 0
    var onPress: () -> Unit = {}
    var tapWorks = true
    var releaseWorks = true
    var keyboardTop = Int.MAX_VALUE
    var written: String? = null
    var refreshed: (UiNode) -> UiNode? = { it }
    override fun read() = root
    override fun refresh(node: UiNode) = refreshed(node)
    override fun isUnderAnotherWindow(x: Int, y: Int) = y >= keyboardTop
    override fun press(x: Int, y: Int): Boolean { presses++; onPress(); return tapWorks }
    override fun release(x: Int, y: Int): Boolean { taps.add(x to y); return releaseWorks }
    override fun cancelPress(x: Int, y: Int) { cancels++ }
    override fun setText(node: UiNode, value: String): Boolean { written = value; return true }
    val drags = ArrayList<List<Int>>()
    var onDrag: (List<Int>) -> Unit = {}
    val keys = ArrayList<String>()
    var typed = ""
    var keyboard = false
    override fun drag(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMs: Long, holdMs: Long): Sent {
        listOf(fromX, fromY, toX, toY).let { drags.add(it); onDrag(it) }
        time += durationMs + holdMs
        return sent
    }
    var sent = Sent.DONE
    var focused = false
    override fun isFieldFocused() = focused
    override fun typeKeys(text: String): Sent { typed = text; return if (text.all { it.code < 128 }) sent else Sent.REFUSED }
    override fun pressKey(key: String): Sent { keys.add(key); keyboard = false; return sent }
    override fun isKeyboardOpen() = keyboard
    var copied = ""
    override fun currentApp() = "com.shop"
    override fun getClipboard() = copied
    override fun setClipboard(text: String) { copied = text }
    override fun picture(node: UiNode?) = byteArrayOf(1)
    override fun preview() = byteArrayOf(2)
    val pinches = ArrayList<List<Int>>()
    override fun pinch(x: Int, y: Int, from: Pair<Int, Int>, to: Pair<Int, Int>, durationMs: Long): Sent {
        pinches.add(listOf(x, y, from.first, from.second, to.first, to.second))
        return sent
    }
    var notes: List<Note>? = listOf(Note("Order 5", "Ready") { true })
    override fun notifications(app: String) = notes
    var isWatched = false
    override fun touches(watch: Boolean): List<Act> {
        isWatched = watch
        return listOf(Act("tap", "com.shop", listOf(Target(Role.BUTTON, "Log in")), 1 to 2), Act("fill", "com.shop"))
    }
    override fun nowMs() = time
    override fun sleepMs(ms: Long) { time += ms; onTime(time) }
}

/** A person with a phone: 1000 by 2000 points, one point is one dp. */
class Person(var root: UiNode, private val backGesture: Boolean = true) {
    var over: (Int, Int) -> Over? = { _, _ -> null }
    var time = 1000L
    var keyboard = false
    var app = "com.shop"
    var fresh: (UiNode) -> UiNode? = { old ->
        var now: UiNode? = null
        root.walk { if (it.editable && it.hint == old.hint) now = it }
        now
    }
    val recorder = Recorder({ Seen(root, app, keyboard) }, { x, y -> over(x, y) }, { fresh(it) })

    fun hold(vararg fingers: Pair<Int, Int>, ms: Long = 50) {
        recorder.move(fingers.toList(), time, Panel(1000, 2000, 1f, 400, backGesture))
        time += ms
    }
    fun touch(x: Int, y: Int, toX: Int = x, toY: Int = y, ms: Long = 50, after: () -> Unit = {}) {
        hold(x to y, ms = ms)
        if (toX != x || toY != y) hold(toX to toY)
        hold(ms = 1000)
        after()
    }
    fun act() = recorder.take().single()
}

fun rows(bounds: Bounds, more: Set<Direction>? = null, id: String = "", vararg nodes: UiNode) = UiNode("android.widget.ListView",
    resourceId = id, bounds = bounds, scrollable = true, more = more, children = nodes.toList())

fun button(name: String, top: Int = 0, enabled: Boolean = true) =
    UiNode("android.widget.Button", text = name, bounds = Bounds(0, top, 100, top + 50), clickable = true, enabled = enabled)
fun label(name: String, top: Int = 0) = UiNode("android.widget.TextView", text = name, bounds = Bounds(0, top, 100, top + 50))
fun field(hint: String, text: String = "", password: Boolean = false, top: Int = 0) =
    UiNode("android.widget.EditText", text = text, hint = hint, bounds = Bounds(0, top, 100, top + 50), editable = true, clickable = true, password = password)
fun page(vararg nodes: UiNode) = UiNode("android.widget.FrameLayout", bounds = Bounds(0, 0, 1000, 2000), children = nodes.toList())
fun layer(vararg nodes: UiNode) = UiNode("android.view.View", bounds = Bounds(0, 0, 1000, 2000), children = nodes.toList())
fun target(role: Role, name: String) = Target(role, name)
fun box(vararg nodes: UiNode, top: Int = 0, height: Int = 50) =
    UiNode("android.view.View", bounds = Bounds(0, top, 100, top + height), children = nodes.toList())
fun list(vararg nodes: UiNode) =
    UiNode("android.view.View", scrollable = true, bounds = Bounds(0, 0, 1000, 1000), children = nodes.toList())
fun card(name: String, price: String, top: Int = 0) = UiNode("android.view.View", clickable = true, bounds = Bounds(0, top, 1000, top + 90),
    children = listOf(label(name, top), label(price, top + 20), button("Heart", top)))
fun switch(on: Boolean) = UiNode("android.view.View", description = "Sound", checkable = true, checked = on, clickable = true, bounds = Bounds(0, 0, 50, 50))

/** Rows of 100 px in a window of 1000 px that moves with the finger. */
class Scrolling(var rows: Int, start: Int, private val bar: UiNode? = null) {
    var ticker: UiNode? = null
        set(value) { field = value; show() }
    var wrap: (UiNode) -> UiNode = { page(*listOfNotNull(it, bar, ticker).toTypedArray()) }
        set(value) { field = value; show() }
    val screen = FakeScreen(null)
    /** Android tells where the list ends, as Compose does. */
    var tells = false
        set(value) { field = value; show() }
    var offset = start
        set(value) { field = value.coerceIn(0, rows * 100 - 1000); show() }
    init {
        show()
        screen.onDrag = { offset += it[1] - it[3] }
        screen.refreshed = { old -> if (old.text.isEmpty()) old else Matcher.find(screen.root!!, target(Role.TEXT, old.text)).firstOrNull() }
    }
    private fun show() {
        val visible = (0 until rows).map { it to it * 100 - offset }.filter { it.second > -100 && it.second < 1000 }
            .map { (row, top) -> UiNode("android.widget.TextView", text = "Item $row", bounds = Bounds(0, maxOf(0, top), 1000, minOf(1000, top + 100))) }
        val more = if (tells) HashSet<Direction>() else null
        if (offset > 0) more?.add(Direction.UP)
        if (offset < rows * 100 - 1000) more?.add(Direction.DOWN)
        val list = UiNode("android.view.View", scrollable = true, bounds = Bounds(0, 0, 1000, 1000), children = visible, more = more)
        screen.root = wrap(list)
    }
}

fun expectError(code: String, action: () -> Unit): CommandError {
    try { action() } catch (error: CommandError) {
        check(error.code == code) { "expected $code, got ${error.code}: ${error.message}" }
        return error
    }
    throw IllegalStateException("expected $code, but the command passed")
}

fun main() {
    val login = target(Role.BUTTON, "Log in")
    val row = { name: String -> target(Role.TEXT, name) }
    val tests = linkedMapOf<String, () -> Unit>(
        "a part of the name is enough when the match is not exact" to {
            val root = page(label("Total 120 cars"), label("Cars", 60))
            check(Matcher.find(root, Target(Role.TEXT, "CARS", exact = false)).size == 2)
            check(Matcher.find(root, target(Role.TEXT, "Cars")).size == 1)
        },
        "searches inside another element and never returns the element itself" to {
            val root = page(card("Kia", "100"), card("BMW", "200", 100))
            val kia = Target(Role.BUTTON, has = listOf(row("Kia")))
            check(Matcher.find(root, Target(Role.BUTTON, "Heart", inside = kia)).single().bounds.top == 0)
            check(Matcher.find(root, Target(Role.BUTTON, inside = kia)).size == 1)
            check(Matcher.find(root, Target(Role.BUTTON, "Heart")).size == 2)
            check(Matcher.find(root, Target(Role.BUTTON, "Heart", inside = Target(Role.BUTTON, has = listOf(row("Audi"))))).isEmpty())
        },
        "every condition of a filter must hold" to {
            val root = page(list(card("Kia", "100"), card("Kia", "200", 100)))
            check(Matcher.find(root, Target(Role.ITEM, has = listOf(row("Kia"), row("200")))).single().bounds.top == 100)
            check(Matcher.find(root, Target(Role.ITEM, has = listOf(row("Kia"), row("300")))).isEmpty())
        },
        "a condition keeps its own parent and is never met by the element itself" to {
            val priced = UiNode("android.view.View", resourceId = "a:id/price", bounds = Bounds(0, 0, 9, 9), children = listOf(label("100")))
            val byPrice = UiNode("android.view.View", clickable = true, bounds = Bounds(0, 0, 90, 90), children = listOf(label("Kia"), priced))
            val root = page(byPrice, card("100", "5", 100))
            val price = Target(Role.TEXT, "100", inside = Target(Role.TEST_ID, "price"))
            check(Matcher.find(root, Target(Role.BUTTON, has = listOf(price))).single() === byPrice)
            val kia = card("Kia", "1")
            check(Matcher.find(page(kia), Target(Role.BUTTON, has = listOf(target(Role.BUTTON, "Heart")))).single() === kia)
        },
        "picks by index from both ends, and nothing beyond them" to {
            val root = page(label("a"), label("b", 60), label("c", 120))
            fun at(index: Int) = Matcher.find(root, Target(Role.TEXT, index = index)).singleOrNull()?.text
            check(listOf(0, 2, -1, -3, 3, -4).map { at(it) } == listOf("a", "c", "c", "a", null, null))
        },
        "list rows are found through a single wrapper, but not through a row" to {
            val rows = arrayOf(box(label("1")), box(label("2"), top = 60))
            check(Matcher.find(page(list(*rows)), Target(Role.ITEM)).size == 2)
            check(Matcher.find(page(list(box(*rows))), Target(Role.ITEM)).size == 2)
            val single = box(label("1"))
            check(Matcher.find(page(list(single)), Target(Role.ITEM)).single() === single)
            val card = card("Kia", "100")
            check(Matcher.find(page(list(card)), Target(Role.ITEM, has = listOf(row("100")))).single() === card)
            check(Matcher.find(page(*rows), Target(Role.ITEM)).isEmpty())
        },
        "finds a switch by its name and a sheet by its title" to {
            val sheet = UiNode("android.view.View", pane = "Bottom Sheet", bounds = Bounds(0, 0, 9, 9), children = listOf(label("Kia")))
            val root = page(switch(true), button("Sound"), sheet)
            check(Matcher.find(root, target(Role.SWITCH, "Sound")).single().checkable)
            check(Matcher.find(root, Target(Role.TEXT, inside = target(Role.SHEET, "Bottom Sheet"))).single().text == "Kia")
            check(Matcher.find(root, Target(Role.SHEET)).size == 1)
        },
        "find all answers at once, even when there is nothing" to {
            val screen = FakeScreen(page(label("a"), label("a", 60)))
            check(Commands(screen).findAll(row("a")).size == 2)
            check(Commands(screen).findAll(row("b")).isEmpty() && screen.time == 0L)
        },
        "a nameless element is found by the text on its line, the closest one" to {
            fun at(x: Int, top: Int, isSwitch: Boolean = false, height: Int = 50, name: String = "") = UiNode("android.view.View", description = name,
                clickable = true, checkable = isSwitch, bounds = Bounds(x, top, x + 50, top + height))
            val near = { role: Role, name: String -> Target(role, near = row(name)) }
            val hatch = at(500, 0, isSwitch = true)
            val far = at(800, 0, isSwitch = true)
            val roof = at(500, 60, isSwitch = true)
            val root = page(label("Hatch"), hatch, far, label("Roof", 60), roof, label("Interior", 120))
            check(Matcher.find(root, near(Role.SWITCH, "Hatch")).single() === hatch)
            check(Matcher.find(root, near(Role.SWITCH, "Roof")).single() === roof)
            check(Matcher.find(root, near(Role.SWITCH, "Interior")).isEmpty() && Matcher.find(root, near(Role.SWITCH, "No")).isEmpty())
            check(Matcher.find(root, near(Role.SWITCH, "Hatch").copy(index = 1)).isEmpty())
            check(Matcher.find(page(label("Hatch"), at(0, 40, isSwitch = true)), near(Role.SWITCH, "Hatch")).isEmpty())
            val heart = at(300, 200, name = "Heart")
            val share = at(400, 200, name = "Share")
            val left = page(at(100, 200), heart, share, at(900, 200))
            check(Matcher.find(left, Target(Role.BUTTON, near = target(Role.BUTTON, "Share"))).single() === heart)
            check(Matcher.find(left, Target(Role.BUTTON, "Share", near = target(Role.BUTTON, "Heart"))).single() === share)
            check(Matcher.find(page(label("Kia"), label("Kia", 60), at(200, 0), at(200, 60)), near(Role.BUTTON, "Kia")).size == 2)
        },
        "a row around the caption is not what stands next to it" to {
            val sound = UiNode("android.view.View", checkable = true, clickable = true, bounds = Bounds(500, 0, 550, 50))
            val line = UiNode("android.view.View", clickable = true, bounds = Bounds(0, 0, 1000, 50), children = listOf(label("Sound"), sound))
            check(Matcher.find(page(line), Target(Role.BUTTON, near = row("Sound"))).single() === sound)
            val beside = UiNode("android.widget.TextView", text = "Turned on", bounds = Bounds(1000, 0, 1100, 50))
            check(Matcher.find(page(line, beside), Target(Role.TEXT, near = Target(Role.BUTTON, has = listOf(row("Sound"))))).single() === beside)
            val holder = UiNode("android.view.View", clickable = true, bounds = Bounds(200, 0, 1000, 50), children = listOf(sound))
            check(Matcher.find(page(label("Sound"), holder), Target(Role.BUTTON, near = row("Sound"))).single() === sound)
            val cover = UiNode("android.view.View", clickable = true, bounds = Bounds(0, 0, 1000, 50))
            check(Matcher.find(page(label("Sound"), sound, cover), Target(Role.BUTTON, near = row("Sound"))).single() === sound)
        },
        "a caption takes the switch of its own group, not the closer one of the neighbour" to {
            fun pair(name: String, x: Int) = UiNode("android.view.View", bounds = Bounds(x, 0, x + 500, 50), children = listOf(
                UiNode("android.widget.TextView", text = name, bounds = Bounds(x, 0, x + 100, 50)),
                UiNode("android.view.View", checkable = true, clickable = true, bounds = Bounds(x + 440, 0, x + 490, 50))))
            val roof = pair("Roof", 500)
            check(Matcher.find(page(pair("Hatch", 0), roof), Target(Role.SWITCH, near = row("Roof"))).single() === roof.children[1])
        },
        "in a row the neighbour is looked for in the same row" to {
            fun half(name: String, x: Int) = UiNode("android.view.View", bounds = Bounds(x, 0, x + 500, 50), children = listOf(
                UiNode("android.widget.TextView", text = name, bounds = Bounds(x, 0, x + 100, 50)),
                UiNode("android.widget.TextView", text = "Price", bounds = Bounds(x + 200, 0, x + 300, 50))))
            val (kia, bmw) = listOf(half("Kia", 0), half("BMW", 500))
            val heart = UiNode("android.view.View", clickable = true, bounds = Bounds(400, 0, 450, 50))
            val withHeart = UiNode("android.view.View", bounds = kia.bounds, children = kia.children + heart)
            val root = page(list(withHeart, bmw))
            val near = { name: String, holder: Target -> Matcher.find(root, Target(Role.BUTTON, near = row(name), inside = holder)) }
            check(near("Price", Target(Role.ITEM, has = listOf(row("Kia")))).single() === heart)
            check(near("BMW", Target(Role.ITEM, has = listOf(row("Kia")))).isEmpty())
            check(Matcher.find(page(list(bmw, withHeart)), Target(Role.BUTTON, near = row("Kia"), inside = Target(Role.ITEM))).single() === heart)
            val lost = Target(Role.BUTTON, "Yes", near = row("No such one"))
            check(expectError("not_found") { Commands(FakeScreen(page(button("Yes")))).tap(lost, 50) }.similar.isEmpty())
            check(near("BMW", Target(Role.ITEM)).isEmpty() && near("Kia", Target(Role.ITEM)).single() === heart)
        },
        "one of two is whatever is on the screen" to {
            val either = Target(Role.EITHER, any = listOf(row("Done"), target(Role.BUTTON, "Yes")))
            check(Matcher.find(page(label("Done")), either).single().text == "Done")
            check(Matcher.find(page(button("Yes")), either).single().text == "Yes")
            check(Matcher.find(page(label("No")), either).isEmpty())
            val both = page(button("Yes"), label("Done", 60))
            check(Matcher.find(both, either).map { it.text } == listOf("Yes", "Done"))
            check(Matcher.find(both, either.copy(index = -1)).single().text == "Done")
            check(Matcher.find(page(card("Kia", "100")), Target(Role.TEXT, "100", inside = Target(Role.EITHER, any = listOf(Target(Role.BUTTON, has = listOf(row("Kia"))))))).size == 1)
            val screen = FakeScreen(both)
            expectError("ambiguous") { Commands(screen).tap(either, 50) }
            check(expectError("not_found") { Commands(FakeScreen(page())).tap(either, 50) }.message == "text(\"Done\") or button(\"Yes\") was not found in 50 ms")
        },
        "a list is read only when it has stopped" to {
            val screen = FakeScreen(page())
            screen.onTime = { screen.root = page(label("Kia", maxOf(0, 600 - it.toInt()))) }
            screen.onTime(0)
            val read = Commands(screen).readAll(row("Kia"), 5000)
            check(read.single().bounds.top == 0 && screen.time in 750..850) { screen.time }
            val texts = FakeScreen(page())
            texts.onTime = { texts.root = page(label(if (it < 100) "Uploading" else "Kia")) }
            texts.onTime(0)
            check(Commands(texts).readAll(Target(Role.TEXT), 5000).single().text == "Kia")
            check(Commands(FakeScreen(page())).readAll(row("Kia"), 0).isEmpty())
            val restless = FakeScreen(page())
            restless.onTime = { restless.root = page(label("Kia", it.toInt() % 1000)) }
            expectError("moving") { Commands(restless).readAll(row("Kia"), 500) }
            check(restless.time in 500..550) { restless.time }
        },
        "a missing element is an answer for appears, a missing window is not" to {
            val screen = FakeScreen(page())
            screen.onTime = { if (it >= 300) screen.root = page(label("Done"), label("Done", 60)) }
            check(!Commands(screen).appears(row("Done"), 200) && screen.time in 200..220) { screen.time }
            check(Commands(screen).appears(row("Done"), 1000) && screen.time in 300..320) { screen.time }
            expectError("no_screen") { Commands(FakeScreen(null)).appears(row("Done"), 100) }
            val between = FakeScreen(null)
            between.onTime = { if (it >= 500) between.root = page(label("Done")) }
            check(Commands(between).appears(row("Done"), 100) && !Commands(between).appears(row("No"), 100))
        },
        "find all never takes a missing window for an empty screen" to {
            expectError("no_screen") { Commands(FakeScreen(null)).findAll(row("a")) }
        },
        "waits for the text, the value, the state and the count" to {
            val field = field("Name", "Anna")
            val screen = FakeScreen(null)
            screen.onTime = { screen.root = if (it < 100) page() else page(field, switch(true), label("Total  5", 200), button("Yes", 300, enabled = false)) }
            screen.onTime(0)
            val commands = Commands(screen)
            commands.check(Target(Role.TEXT, "Total", exact = false), State.TEXT, 500, "Total 5")
            check(screen.time in 100..120) { screen.time }
            commands.check(Target(Role.TEXT, "Total", exact = false), State.CONTAINS_TEXT, 0, "TOTAL")
            commands.check(target(Role.FIELD, "Name"), State.VALUE, 0, "Anna")
            commands.check(target(Role.SWITCH, "Sound"), State.CHECKED, 0)
            commands.check(target(Role.BUTTON, "Yes"), State.DISABLED, 0)
            commands.check(Target(Role.FIELD), State.COUNT, 0, count = 1)
            commands.check(Target(Role.SHEET), State.COUNT, 0, count = 0)
        },
        "a wrong value is told from a good one" to {
            val wrong = UiNode("android.widget.EditText", hint = "Price", bounds = Bounds(0, 0, 100, 50), editable = true, invalid = true)
            val commands = Commands(FakeScreen(page(wrong, field("Name", top = 100))))
            commands.check(target(Role.FIELD, "Price"), State.INVALID, 0)
            commands.check(target(Role.FIELD, "Name"), State.VALID, 0)
            check(expectError("wrong_state") { commands.check(target(Role.FIELD, "Price"), State.VALID, 50) }.actual == "invalid")
            check(expectError("wrong_state") { commands.check(target(Role.FIELD, "Name"), State.INVALID, 50) }.actual == "valid")
        },
        "a wrong state says what is there instead" to {
            val commands = Commands(FakeScreen(page(field("Name", "Anna"), switch(true), label("5", 200), button("Yes", 300))))
            fun actual(target: Target, state: State, text: String = "", count: Int = 0) =
                expectError("wrong_state") { commands.check(target, state, 50, text, count) }.actual
            check(actual(target(Role.FIELD, "Name"), State.VALUE, "Ann") == "Anna")
            check(actual(row("5"), State.TEXT, "6") == "5")
            check(actual(row("5"), State.CONTAINS_TEXT, "55") == "5")
            check(actual(target(Role.SWITCH, "Sound"), State.UNCHECKED) == "checked")
            check(actual(target(Role.BUTTON, "Yes"), State.DISABLED) == "enabled")
            check(actual(Target(Role.FIELD), State.COUNT, count = 2) == "1")
            expectError("not_found") { commands.check(row("6"), State.TEXT, 50, "6") }
        },
        "what only looks like a switch is not checked and not tapped" to {
            val screen = FakeScreen(page(label("Vibration"), switch(true)))
            for (checked in listOf(true, false)) {
                expectError("not_checkable") { Commands(screen).setChecked(row("Vibration"), checked, 50) }
                expectError("not_checkable") { Commands(screen).check(row("Vibration"), if (checked) State.CHECKED else State.UNCHECKED, 50) }
            }
            check(screen.presses == 0)
        },
        "an action that may have reached the app is reported as unknown" to {
            val screen = FakeScreen(page(list(label("a")), field("Code", top = 60))).apply { sent = Sent.UNKNOWN }
            val commands = Commands(screen)
            expectError("not_confirmed") { commands.swipe(null, Direction.UP, 0.5, 100, 1000) }
            expectError("not_confirmed") { commands.pressKey("enter") }
            expectError("not_confirmed") { commands.type(target(Role.FIELD, "Code"), "1", 1000) }
            screen.sent = Sent.REFUSED
            expectError("not_injected") { commands.swipe(null, Direction.UP, 0.5, 100, 1000) }
            expectError("not_injected") { commands.pressKey("enter") }
        },
        "a password value never leaves the phone" to {
            val secret = field("Password", "secret", password = true)
            check(Matcher.innerText(secret) == "******" && Matcher.innerText(box(label("Sign in"), secret)) == "Sign in")
            val commands = Commands(FakeScreen(page(field("Password", "secret", password = true))))
            check(expectError("wrong_state") { commands.check(target(Role.FIELD, "Password"), State.VALUE, 50, "x") }.actual == "******")
        },
        "a double tap is two touches, a long press rests between down and up" to {
            val screen = FakeScreen(page(button("Log in")))
            Commands(screen).tap(login, 1000, times = 2)
            check(screen.presses == 2 && screen.taps.size == 2 && screen.time < 300)
            val slow = FakeScreen(page(button("Log in")))
            Commands(slow).tap(login, 1000, holdMs = 700)
            check(slow.presses == 1 && slow.taps.size == 1 && slow.time >= 700)
        },
        "a failed first touch is not followed by the second" to {
            val screen = FakeScreen(page(button("Log in"))).apply { releaseWorks = false }
            expectError("not_confirmed") { Commands(screen).tap(login, 1000, times = 2) }
            check(screen.presses == 1)
        },
        "types with keys and refuses letters the keyboard does not have" to {
            val screen = FakeScreen(page(field("Code")))
            Commands(screen).type(target(Role.FIELD, "Code"), "1234", 1000)
            check(screen.typed == "1234" && screen.taps.size == 1)
            expectError("not_typable") { Commands(screen).type(target(Role.FIELD, "Code"), "Zoë", 1000) }
        },
        "a switch is tapped only when it has to change, and the change is checked" to {
            val sound = target(Role.SWITCH, "Sound")
            val screen = FakeScreen(page(switch(true)))
            Commands(screen).setChecked(sound, true, 1000)
            check(screen.taps.isEmpty())
            expectError("wrong_state") { Commands(screen).setChecked(sound, false, 1000) }
            check(screen.taps.size == 1)
            val works = FakeScreen(page(switch(true)))
            works.onPress = { works.root = page(switch(false)) }
            Commands(works).setChecked(sound, false, 1000)
        },
        "a swipe moves the finger the named way, a scroll moves the content" to {
            val screen = FakeScreen(page(list(label("a"))))
            val commands = Commands(screen)
            commands.swipe(null, Direction.UP, 0.5, 100, 1000)
            check(screen.drags.last() == listOf(500, 1500, 500, 500)) { screen.drags }
            commands.swipe(null, Direction.LEFT, 0.5, 100, 1000)
            check(screen.drags.last() == listOf(750, 1000, 250, 1000)) { screen.drags }
            commands.scroll(null, Direction.DOWN, 0.5, 1000)
            check(screen.drags.last() == listOf(500, 750, 500, 250)) { screen.drags }
            commands.scroll(row("a"), Direction.RIGHT, 0.5, 1000)
            check(screen.drags.last() == listOf(75, 25, 25, 25)) { screen.drags }
        },
        "a form that still slides in is swiped only when it stops" to {
            val form = Target(Role.TEST_ID, "form")
            fun slid(time: Long) = page(UiNode("android.view.View", resourceId = "a:id/form", bounds = Bounds(0, maxOf(0, 1000 - time.toInt() * 2), 1000, 1000)))
            val screen = FakeScreen(slid(0))
            screen.onTime = { screen.root = slid(it) }
            screen.refreshed = { Matcher.find(screen.root!!, form).single() }
            Commands(screen).swipe(form, Direction.DOWN, 0.5, 100, 5000)
            check(screen.drags.single() == listOf(500, 250, 500, 750)) { screen.drags }
            val restless = FakeScreen(slid(250))
            restless.refreshed = { button("on the way") }
            expectError("moving") { Commands(restless).swipe(form, Direction.DOWN, 0.5, 100, 300) }
            check(restless.drags.isEmpty())
            Commands(restless).swipe(form, Direction.DOWN, 0.5, 100, 5000)
            check(restless.drags.size == 1)
            restless.time = 0
            expectError("moving") { Commands(restless).picture(form, 1000) {} }
        },
        "a list at its end is not touched, and the answer says it did not move" to {
            val list = Scrolling(20, 0).apply { tells = true }
            val commands = Commands(list.screen)
            check(!commands.scroll(null, Direction.UP, 0.5, 1000) && list.screen.drags.isEmpty())
            check(commands.scroll(null, Direction.DOWN, 0.5, 1000) && list.offset == 500) { list.offset }
            val silent = Scrolling(20, 0)
            check(!Commands(silent.screen).scroll(null, Direction.UP, 0.5, 1000) && silent.screen.drags.size == 2)
        },
        "scrolls to both ends, waits for the next page there and gives up on an endless list" to {
            val list = Scrolling(40, 0).apply { tells = true }
            Commands(list.screen).scrollToEnd(null, Direction.DOWN, 60000)
            check(list.offset == 3000) { list.offset }
            Commands(list.screen).scrollToEnd(null, Direction.UP, 60000)
            check(list.offset == 0) { list.offset }
            val drags = list.screen.drags.size
            Commands(list.screen).scrollToEnd(null, Direction.UP, 60000)
            check(list.screen.drags.size == drags)
            val growing = Scrolling(20, 0).apply { tells = true }
            var full = -1L
            growing.screen.onTime = {
                if (growing.offset == 1000 && full < 0) full = it
                if (full >= 0 && it > full + 500) { growing.rows = 30; growing.offset += 0 }
            }
            Commands(growing.screen).scrollToEnd(null, Direction.DOWN, 60000)
            check(growing.offset == 2000) { growing.offset }
            val endless = Scrolling(20, 0)
            endless.screen.onTime = { endless.rows = endless.offset / 100 + 30 }
            expectError("endless") { Commands(endless.screen).scrollToEnd(null, Direction.DOWN, 5000) }
        },
        "a swipe waits until the content comes to rest" to {
            val list = Scrolling(100, 0).apply { tells = true }
            var stopped = 0L
            list.screen.onTime = { if (it < 1500) { list.offset += 40; stopped = it } }
            Commands(list.screen).swipe(null, Direction.UP, 0.5, 100, 1000)
            check(stopped > 1400 && list.screen.time in 1500..1700) { list.screen.time }
            val carousel = Scrolling(100, 0)
            carousel.screen.onTime = { carousel.offset = (it % 1000).toInt() }
            Commands(carousel.screen).swipe(null, Direction.UP, 0.5, 100, 1000)
            check(carousel.screen.time in 5000..5600) { carousel.screen.time }
            expectError("still_moving") { Commands(carousel.screen).waitStill(1000) }
            Commands(list.screen).waitStill(1000)
            Commands(FakeScreen(page(label("a")))).waitStill(1000)
        },
        "a finger does not start on a button that floats over the list" to {
            val filters = UiNode("android.view.View", clickable = true, bounds = Bounds(400, 700, 600, 800))
            val screen = FakeScreen(page(list(label("a")), filters))
            Commands(screen).scroll(null, Direction.DOWN, 0.5, 1000)
            check(screen.drags.first() == listOf(250, 750, 250, 250)) { screen.drags }
        },
        "tabs that turn sideways do not stop the list inside them" to {
            val list = Scrolling(40, 0).apply { tells = true }
            fun tabs(inner: UiNode) = page(UiNode("android.view.View", scrollable = true, more = setOf(Direction.LEFT),
                bounds = Bounds(0, 0, 1000, 1000), children = listOf(inner)))
            list.wrap = ::tabs
            check(Commands(list.screen).scroll(null, Direction.DOWN, 0.5, 1000) && list.offset == 500) { list.offset }
            Commands(list.screen).scrollToEnd(null, Direction.DOWN, 60000)
            check(list.offset == 3000) { list.offset }
            val drags = list.screen.drags.size
            check(!Commands(list.screen).scroll(null, Direction.DOWN, 0.5, 1000) && list.screen.drags.size == drags)
            Commands(list.screen).scroll(null, Direction.LEFT, 0.5, 1000)
            check(list.screen.drags.last() == listOf(250, 500, 750, 500)) { list.screen.drags.last() }
        },
        "a list pulled to its end is given time to spring back" to {
            fun spent(start: Int, act: (Commands) -> Unit): Long {
                val list = Scrolling(40, start).apply { tells = true }
                act(Commands(list.screen))
                return list.screen.time
            }
            val scroll = { it: Commands -> it.scroll(null, Direction.DOWN, 0.5, 5000); Unit }
            check(spent(2900, scroll) - spent(1500, scroll) == 300L) { listOf(spent(2900, scroll), spent(1500, scroll)) }
            val swipe = { it: Commands -> it.swipe(null, Direction.UP, 0.5, 100, 5000) }
            check(spent(2900, swipe) - spent(1500, swipe) == 300L) { listOf(spent(2900, swipe), spent(1500, swipe)) }
            val back = { it: Commands -> it.swipe(null, Direction.DOWN, 0.5, 100, 5000) }
            check(spent(100, back) - spent(1500, back) == 300L) { listOf(spent(100, back), spent(1500, back)) }
        },
        "a list inside a page that has ended is scrolled on" to {
            fun nested(rows: Int = 40) = Scrolling(rows, 0).apply {
                tells = true
                wrap = { page(UiNode("android.view.View", description = "Page", scrollable = true, more = setOf(Direction.UP),
                    bounds = Bounds(0, 0, 1000, 1200), children = listOf(it))) }
            }
            val one = nested()
            check(Commands(one.screen).scroll(null, Direction.DOWN, 0.5, 1000) && one.offset == 500) { one.offset }
            for (holder in listOf(null, target(Role.ICON, "Page"))) {
                val all = nested()
                Commands(all.screen).scrollToEnd(holder, Direction.DOWN, 60000)
                check(all.offset == 3000) { all.offset }
            }
            val row = nested()
            Commands(row.screen).scrollTo(row("Item 30"), Direction.DOWN, 60000)
            check(3000 - row.offset in 1..899) { row.offset }
            val outer = nested()
            var pageAt = 0
            outer.wrap = { page(UiNode("android.view.View", description = "Header $pageAt", scrollable = true,
                more = setOf(if (pageAt < 2) Direction.DOWN else Direction.UP), bounds = Bounds(0, 0, 1000, 1200), children = listOf(it))) }
            val move = outer.screen.onDrag
            outer.screen.onDrag = { if (pageAt < 2) { pageAt++; outer.offset += 0 } else if (it[1] < 1000) move(it) }
            Commands(outer.screen).scrollToEnd(null, Direction.DOWN, 60000)
            check(outer.offset == 3000) { outer.offset }
        },
        "a row at the top of its list is not pulled" to {
            val list = Scrolling(40, 0).apply { tells = true }
            check(!Commands(list.screen).scroll(target(Role.TEXT, "Item 3"), Direction.UP, 0.5, 1000) && list.screen.drags.isEmpty())
        },
        "a row cut by the edge of a small list is moved in that list" to {
            val list = Scrolling(40, 50).apply { tells = true }
            val big = UiNode("android.view.View", scrollable = true, more = setOf(Direction.UP, Direction.DOWN), bounds = Bounds(0, 1000, 1000, 2500))
            list.wrap = { page(it, big) }
            Commands(list.screen).scrollTo(row("Item 10"), Direction.DOWN, 60000)
            check(1000 - list.offset in 1..899) { list.offset }
        },
        "one scroll waits for the next page too" to {
            val list = Scrolling(20, 1000).apply { tells = true }
            list.screen.onTime = { if (it >= 300 && list.rows == 20) { list.rows = 30; list.offset += 0 } }
            check(Commands(list.screen).scroll(null, Direction.DOWN, 0.5, 5000) && list.offset == 1500) { list.offset }
        },
        "waiting for rest needs a screen" to {
            val list = Scrolling(100, 0)
            val seen = list.screen.root
            list.screen.root = null
            expectError("no_screen") { Commands(list.screen).waitStill(300) }
            list.screen.time = 0
            list.screen.onTime = { if (it >= 200) { list.screen.root = seen; if (it < 1500) list.offset += 40 } }
            Commands(list.screen).waitStill(5000)
            check(list.screen.time in 1500..1700) { list.screen.time }
        },
        "a page with only a sideways list is still pulled down" to {
            val carousel = UiNode("android.view.View", scrollable = true, more = setOf(Direction.LEFT), bounds = Bounds(0, 0, 1000, 1000))
            val screen = FakeScreen(page(carousel))
            Commands(screen).scroll(null, Direction.DOWN, 0.5, 1000)
            check(screen.drags.isNotEmpty()) { screen.drags }
        },
        "a finger starts above a bar as wide as the list" to {
            val bar = UiNode("android.view.View", clickable = true, bounds = Bounds(0, 850, 1000, 1000))
            val list = Scrolling(40, 0, bar).apply { tells = true }
            val move = list.screen.onDrag
            list.screen.onDrag = { if (it[1] < 850) move(it) }
            Commands(list.screen).scrollToEnd(null, Direction.DOWN, 60000)
            check(list.offset == 3000) { list.offset }
        },
        "a finger avoids buttons in an element, on a page and sideways" to {
            val over = UiNode("android.view.View", clickable = true, bounds = Bounds(400, 700, 600, 800))
            val named = UiNode("android.view.View", description = "List", scrollable = true, bounds = Bounds(0, 0, 1000, 1000))
            fun fresh() = page(UiNode("android.view.View", description = "List", scrollable = true, bounds = named.bounds), over)
            val screen = object : Screen by FakeScreen(null) {
                val drags = ArrayList<List<Int>>()
                override fun read() = fresh()
                override fun drag(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMs: Long, holdMs: Long): Sent {
                    drags.add(listOf(fromX, fromY, toX, toY)); return Sent.DONE
                }
            }
            Commands(screen).scroll(target(Role.ICON, "List"), Direction.DOWN, 0.5, 1000)
            check(screen.drags.all { it == listOf(250, 750, 250, 250) }) { screen.drags }
            val low = FakeScreen(page(list(label("a")), UiNode("android.view.View", clickable = true, bounds = Bounds(400, 1500, 600, 1700))))
            Commands(low).swipe(null, Direction.UP, 0.6, 100, 1000)
            check(low.drags.first() == listOf(250, 1600, 250, 400)) { low.drags }
            val side = FakeScreen(page(list(label("a")), UiNode("android.view.View", clickable = true, bounds = Bounds(700, 400, 800, 600))))
            Commands(side).scroll(null, Direction.RIGHT, 0.5, 1000)
            check(side.drags.first() == listOf(750, 250, 250, 250)) { side.drags }
        },
        "a still thing over a moving list does not pass for a row" to {
            val list = Scrolling(100, 0)
            list.ticker = UiNode("android.view.View", bounds = Bounds(490, 490, 510, 510))
            list.screen.refreshed = { old -> var same: UiNode? = null; list.screen.root!!.walk { if (it.text == old.text) same = it }; same }
            list.screen.onTime = { if (it < 1500) list.offset += 40 }
            Commands(list.screen).waitStill(5000)
            check(list.screen.time in 1500..1700) { list.screen.time }
            val padded = Scrolling(100, 0)
            val padding = UiNode("android.view.View", description = "Background", bounds = Bounds(0, 0, 1000, 1000))
            padded.wrap = { page(list(padding, *it.children.filter { row -> row.bounds.top % 100 != 0 }.toTypedArray())) }
            padded.offset = 1
            val rowSearch = padded.screen.refreshed
            padded.screen.refreshed = { if (it.description == "Background") it else rowSearch(it) }
            padded.screen.onTime = { if (it < 1500) padded.offset += 40 }
            Commands(padded.screen).waitStill(5000)
            check(padded.screen.time in 1500..1700) { padded.screen.time }
            val rows = Scrolling(100, 0).apply { tells = true }
            rows.screen.onTime = { if (it < 1500 && rows.screen.drags.isNotEmpty()) rows.offset += 40 }
            Commands(rows.screen).swipe(row("Item 5"), Direction.UP, 0.5, 100, 1000)
            check(rows.screen.time in 1500..1700) { rows.screen.time }
            val pictures = FakeScreen(null)
            fun photo(number: Long) = page(list(UiNode("android.view.View", description = "Photo $number", bounds = Bounds(0, -50, 1000, 1050))))
            pictures.root = photo(0)
            pictures.onTime = { if (it < 1500) pictures.root = photo(it) }
            Commands(pictures).waitStill(5000)
            check(pictures.time in 1490..1700) { pictures.time }
        },
        "an element without a list does not scroll another one to its end" to {
            val list = Scrolling(40, 0, label("Header", 1500))
            expectError("not_scrollable") { Commands(list.screen).scrollToEnd(target(Role.TEXT, "Header"), Direction.DOWN, 60000) }
            check(list.offset == 0)
        },
        "a list found by its row is scrolled on when the row is gone" to {
            val holder = Target(Role.ITEM, has = listOf(target(Role.TEXT, "Item 0")))
            val outer = Scrolling(40, 0)
            outer.wrap = { inner -> page(list(UiNode("android.view.View", bounds = Bounds(0, 0, 1000, 1000), children = listOf(inner, label("Neighbour", 1200))))) }
            Commands(outer.screen).scrollToEnd(holder, Direction.DOWN, 60000)
            check(outer.offset == 3000) { outer.offset }
        },
        "a clock beside the list does not count as movement" to {
            val list = Scrolling(20, 1000)
            val move = list.screen.onDrag
            list.screen.onDrag = { move(it); list.ticker = label("Time ${list.screen.time}", 1500) }
            check(!Commands(list.screen).scroll(null, Direction.DOWN, 0.5, 1000))
            check(!Commands(list.screen).scroll(target(Role.TEXT, "Item 15"), Direction.DOWN, 0.5, 1000))
        },
        "a screen lost for a moment after the drag does not count as the end" to {
            val list = Scrolling(40, 0)
            val move = list.screen.onDrag
            var back: UiNode? = null
            list.screen.onDrag = { move(it); back = list.screen.root; list.screen.root = null }
            list.screen.onTime = { if (list.screen.root == null && it > 450) list.screen.root = back }
            check(Commands(list.screen).scroll(null, Direction.DOWN, 0.5, 5000))
            list.screen.onTime = {}
            expectError("no_screen") { Commands(list.screen).scroll(null, Direction.DOWN, 0.5, 5000) }
        },
        "scrolls the biggest list, not a carousel inside it" to {
            val carousel = UiNode("android.view.View", scrollable = true, bounds = Bounds(0, 0, 1000, 100))
            val screen = FakeScreen(page(list(carousel)))
            Commands(screen).scroll(null, Direction.DOWN, 0.5, 1000)
            check(screen.drags.first() == listOf(500, 750, 500, 250)) { screen.drags }
        },
        "scrolls to a row below, and back up when it is not there" to {
            val down = Scrolling(40, 0)
            Commands(down.screen).scrollTo(row("Item 35"), Direction.DOWN, 60000)
            check(3500 - down.offset in 1..899) { down.offset }
            val up = Scrolling(40, 2000)
            Commands(up.screen).scrollTo(row("Item 3"), Direction.DOWN, 60000)
            check(300 - up.offset in 1..899) { up.offset }
        },
        "a row cut by the edge is scrolled into full view" to {
            val cut = Scrolling(40, 50)
            Commands(cut.screen).scrollTo(row("Item 10"), Direction.DOWN, 60000)
            check(1000 - cut.offset in 1..899) { cut.offset }
            val first = Scrolling(40, 0)
            Commands(first.screen).scrollTo(row("Item 0"), Direction.DOWN, 60000)
            check(first.offset == 0 && first.screen.drags.isEmpty()) { first.screen.drags }
            val top = Scrolling(40, 0).apply { tells = true }
            Commands(top.screen).scrollTo(row("Item 0"), Direction.DOWN, 60000)
            check(top.screen.drags.isEmpty()) { top.screen.drags }
            val under = Scrolling(40, 1050).apply { tells = true }
            Commands(under.screen).scrollTo(row("Item 10"), Direction.DOWN, 60000)
            check(1000 - under.offset in 1..899) { under.offset }
        },
        "a row under a bottom bar is scrolled out of it" to {
            val bar = UiNode("android.view.View", clickable = true, bounds = Bounds(0, 800, 1000, 1000))
            val screen = Scrolling(40, 0, bar)
            Commands(screen.screen).scrollTo(row("Item 8"), Direction.DOWN, 60000)
            check(850 - screen.offset < 800) { screen.offset }
        },
        "scrolling stops at both ends and names the missing row" to {
            val list = Scrolling(20, 500)
            expectError("not_found") { Commands(list.screen).scrollTo(row("Item 99"), Direction.DOWN, 60000) }
            check(list.offset == 0 && list.screen.time < 30000) { list.screen.time }
            expectError("not_scrollable") { Commands(FakeScreen(page(label("a")))).scroll(null, Direction.DOWN, 0.5, 100) }
        },
        "a page that is shown as a whole has nowhere to scroll" to {
            val whole = page(UiNode("android.widget.ScrollView", bounds = Bounds(0, 0, 1000, 1900), children = listOf(label("a"))))
            val short = FakeScreen(whole)
            check(!Commands(short).scroll(null, Direction.DOWN, 0.5, 15000))
            check(short.time in 1500..1700 && short.drags.isEmpty()) { short.time }
            Commands(short).scrollToEnd(null, Direction.DOWN, 15000)
            check(!Commands(FakeScreen(whole)).scroll(null, Direction.DOWN, 0.5, 100))
            val spinner = UiNode("android.widget.ProgressBar", bounds = Bounds(400, 400, 600, 600))
            fun part(type: String, bottom: Int, vararg inside: UiNode) = UiNode("android.widget.$type", bounds = Bounds(0, 0, 1000, bottom), children = inside.toList())
            var looks = 0
            val unfinished = listOf<() -> UiNode>(
                { page(part("RecyclerView", 1900)) },
                { page(part("RecyclerView", 1900, spinner)) },
                { page(part("RecyclerView", 200, label("Chip"))) },
                { page(part("HorizontalScrollView", 1900, label("Photo"))) },
                { page(part("ScrollView", 1900, label("Row ${looks++ / 50}"))) },
            )
            for ((number, look) in unfinished.withIndex()) {
                val loading = Scrolling(rows = 40, start = 0)
                val shown = loading.wrap
                loading.wrap = { look() }
                loading.screen.onTime = { time -> loading.wrap = if (time >= 2500) shown else { { look() } } }
                check(Commands(loading.screen).scroll(null, Direction.DOWN, 0.5, 15000) && loading.offset > 0) { number }
            }
        },
        "a list that is missing from one look has not ended" to {
            val list = Scrolling(rows = 40, start = 0)
            list.tells = true
            val shown = list.wrap
            fun hide(from: Long, until: Long) {
                list.screen.onTime = { now ->
                    if (now in from until until) list.wrap = { page(label("Loading", 500)) } else list.wrap = shown
                }
            }
            val move = list.screen.onDrag
            list.screen.onDrag = { move(it); hide(list.screen.time, list.screen.time + 700) }
            Commands(list.screen).scrollToEnd(null, Direction.DOWN, 60000)
            check(list.offset == 3000) { list.offset }

            list.offset = 0
            var swallowed = true
            list.screen.onDrag = {
                if (swallowed) hide(list.screen.time + 500, list.screen.time + 1600) else move(it)
                swallowed = false
            }
            check(Commands(list.screen).scroll(null, Direction.DOWN, 0.5, 60000))
            check(list.offset > 0)
        },
        "a list that hides while its next page loads is scrolled on" to {
            val list = Scrolling(rows = 40, start = 2900)
            list.tells = true
            val shown = list.wrap
            var end = Long.MAX_VALUE
            list.screen.onTime = { now ->
                if (list.offset == list.rows * 100 - 1000 && list.rows == 40 && end == Long.MAX_VALUE) end = now
                if (now >= end + 600 && list.rows == 40) list.rows = 60
                val hidden = end != Long.MAX_VALUE && now in end + 600 until end + 1500
                list.wrap = if (hidden) { { page(label("Loading", 500)) } } else shown
            }
            Commands(list.screen).scrollToEnd(null, Direction.DOWN, 60000)
            check(list.offset == 5000) { list.offset }
        },
        "a list that is gone while its next page loads has not ended" to {
            val list = Scrolling(rows = 40, start = 3000)
            list.tells = true
            list.screen.onTime = { if (it >= 300) list.wrap = { page(label("Error", 500)) } }
            expectError("not_scrollable") { Commands(list.screen).scrollToEnd(null, Direction.DOWN, 60000) }
            check(list.screen.time < 5000) { list.screen.time }
        },
        "a page without a list is at rest" to {
            val list = Scrolling(rows = 40, start = 0)
            val gone: (UiNode) -> UiNode = { page(label("Nothing", 500)) }
            list.screen.onTime = { if (it >= 30) list.wrap = gone }
            Commands(list.screen).waitStill(5000)
            check(list.screen.time < 1000) { list.screen.time }
            val sheet = Scrolling(rows = 40, start = 0)
            sheet.screen.onDrag = { sheet.wrap = gone }
            Commands(sheet.screen).swipe(null, Direction.DOWN, 0.6, 200, 5000)
            check(sheet.screen.time < 1500) { sheet.screen.time }
        },
        "a web page that is not built yet is not an empty page" to {
            fun web(vararg nodes: UiNode) = page(UiNode("android.webkit.WebView", bounds = Bounds(0, 0, 1000, 1000), children = nodes.toList()))
            val screen = FakeScreen(web())
            screen.onTime = { if (it >= 300) screen.root = web(label("Delivery")) }
            check(Commands(screen).findAll(target(Role.TEXT, "Delivery")).size == 1)
            val busy = FakeScreen(web())
            busy.onTime = { if (it >= 300) busy.root = web(label("Delivery")) }
            expectError("still_visible") { Commands(busy).check(target(Role.TEXT, "Delivery"), State.HIDDEN, 500) }
            val blank = FakeScreen(web())
            val commands = Commands(blank)
            repeat(5) { check(commands.findAll(target(Role.TEXT, "Delivery")).isEmpty()) }
            check(blank.time < 1500) { blank.time }
        },
        "back waits until the old page is closed" to {
            val screen = FakeScreen(page(list(label("Details"))))
            screen.onTime = {
                if (screen.drags.isEmpty()) {
                    if (it >= 500) screen.root = page(list(label("Details")), label("Feed", 1500))
                    if (it >= 600) screen.root = page(list(label("Feed", 300)))
                }
            }
            val commands = Commands(screen)
            commands.pressKey("back")
            commands.scrollTo(target(Role.TEXT, "Feed"), Direction.DOWN, 3000)
            check(screen.drags.isEmpty())
            check(screen.time in 600..1000) { screen.time }
            check(Matcher.describe(screen.root!!).none { "Details" in it })
        },
        "back is not fooled by a new page that shows through the old one" to {
            val screen = FakeScreen(page(label("Old page")))
            screen.onTime = {
                if (it >= 50) screen.root = page(label("Old page"), label("New page", 500))
                if (it >= 700) screen.root = page(label("New page", 500))
            }
            Commands(screen).pressKey("back")
            check(screen.time in 700..1000) { screen.time }
        },
        "back is not fooled by a timer on the old page" to {
            val screen = FakeScreen(page(label("00:10"), label("Old page", 100)))
            screen.onTime = {
                if (it >= 150) screen.root = page(label("00:09"), label("Old page", 100))
                if (it >= 600) screen.root = page(label("New page", 500))
            }
            Commands(screen).pressKey("back")
            check(screen.time in 600..900) { screen.time }
        },
        "back waits for a new page that is still sliding in" to {
            val screen = FakeScreen(page(label("Old page")))
            screen.onTime = { if (it >= 200) screen.root = page(label("New page", maxOf(100, 1000 - it.toInt()))) }
            Commands(screen).pressKey("back")
            check(screen.time in 900..1200) { screen.time }
        },
        "back keeps to its limit when a web page appears late" to {
            val screen = FakeScreen(page(label("Old page")))
            screen.onTime = { if (it >= 1450) screen.root = page(UiNode("android.webkit.WebView", bounds = Bounds(0, 0, 1000, 1000))) }
            Commands(screen).pressKey("back")
            check(screen.time <= 1700) { screen.time }
        },
        "the next web page is waited for even after a blank one" to {
            fun web(vararg nodes: UiNode) = page(button("Next", 1500), UiNode("android.webkit.WebView", bounds = Bounds(0, 0, 1000, 1000), children = nodes.toList()))
            for (act in listOf<(Commands) -> Unit>({ it.tap(target(Role.BUTTON, "Next"), 1000) }, { it.pressKey("enter") })) {
                val screen = FakeScreen(web())
                val commands = Commands(screen)
                check(commands.findAll(target(Role.TEXT, "Error")).isEmpty())
                act(commands)
                val opened = screen.time
                screen.onTime = { if (it >= opened + 200) screen.root = web(label("Error")) }
                expectError("still_visible") { commands.check(target(Role.TEXT, "Error"), State.HIDDEN, 500) }
            }
        },
        "back that changes nothing does not hang" to {
            val screen = FakeScreen(page(label("Feed")))
            Commands(screen).pressKey("back")
            check(screen.keys == listOf("back") && screen.time in 1500..1700) { screen.time }
        },
        "other keys do not wait" to {
            val screen = FakeScreen(page(label("Feed")))
            Commands(screen).pressKey("enter")
            check(screen.time == 0L) { screen.time }
        },
        "a list that is gone for good is reported at once" to {
            val list = Scrolling(rows = 40, start = 0)
            list.screen.onDrag = { list.wrap = { page(label("Nothing", 500)) } }
            expectError("not_scrollable") { Commands(list.screen).scrollToEnd(null, Direction.DOWN, 60000) }
            check(list.screen.time < 5000) { list.screen.time }
        },
        "a list that loads its next page at the end is scrolled on" to {
            val list = Scrolling(20, 1000)
            var asked = -1L
            val move = list.screen.onDrag
            list.screen.onDrag = { if (list.offset == 1000 && asked < 0) asked = list.screen.time; move(it) }
            list.screen.onTime = { if (asked >= 0 && it > asked + 500) list.rows = 40 }
            Commands(list.screen).scrollTo(row("Item 35"), Direction.DOWN, 60000)
            check(list.offset > 2500)
        },
        "content that never rests does not stop the scrolling" to {
            val list = Scrolling(40, 0)
            list.screen.onTime = { now -> list.ticker = label("Ad $now", 1500) }
            Commands(list.screen).scrollTo(row("Item 30"), Direction.DOWN, 60000)
            check(list.offset > 2000 && list.screen.time < 30000) { list.screen.time }
        },
        "pages of pictures count as movement" to {
            fun pages(number: Int) = page(list(UiNode("android.view.View", description = "Photo $number", bounds = Bounds(0, 0, 1000, 1000))))
            val screen = FakeScreen(pages(1))
            var number = 1
            screen.onDrag = { if (it[0] > it[2] && number < 5) number++; screen.root = pages(number) }
            Commands(screen).scrollTo(target(Role.ICON, "Photo 4"), Direction.RIGHT, 60000)
            check(number == 4) { number }
        },
        "scrolls the list the element lives in" to {
            val sheet = UiNode("android.view.View", pane = "Brands", bounds = Bounds(0, 1000, 1000, 2000), children = listOf(
                UiNode("android.view.View", scrollable = true, bounds = Bounds(0, 1000, 1000, 1400), children = listOf(label("Kia", 1000)))))
            val screen = FakeScreen(page(list(label("a")), sheet))
            expectError("not_found") { Commands(screen).scrollTo(Target(Role.TEXT, "BMW", inside = Target(Role.SHEET)), Direction.DOWN, 5000) }
            check(screen.drags.isNotEmpty() && screen.drags.all { it[1] in 1000..1400 && it[3] in 1000..1400 }) { screen.drags }
        },
        "a finger never starts on the keyboard" to {
            val screen = FakeScreen(page(list(label("a")))).apply { keyboardTop = 600 }
            Commands(screen).scroll(null, Direction.DOWN, 0.5, 1000)
            check(screen.drags.first()[1] < 600 && screen.drags.first()[3] > 0) { screen.drags }
        },
        "waits for a keyboard that is about to open, but not without a field" to {
            val screen = FakeScreen(page()).apply { focused = true }
            screen.onTime = { if (it in 200..230) screen.keyboard = true }
            Commands(screen).hideKeyboard(1000)
            check(screen.keys == listOf("back"))
            val idle = FakeScreen(page())
            Commands(idle).hideKeyboard(1000)
            check(idle.time == 0L && idle.keys.isEmpty())
        },
        "hides the keyboard only when it is open" to {
            val screen = FakeScreen(page())
            Commands(screen).hideKeyboard(100)
            check(screen.keys.isEmpty())
            screen.keyboard = true
            Commands(screen).hideKeyboard(100)
            check(screen.keys == listOf("back"))
        },
        "finds a button by its caption, not a text with the same words" to {
            check(Matcher.find(page(label("Log in"), button("Log in", 60)), login).single().className.endsWith("Button"))
        },
        "finds a Compose button whose caption is a child element" to {
            val compose = UiNode("android.view.View", clickable = true, bounds = Bounds(0, 0, 9, 9), children = listOf(label("Log in")))
            check(Matcher.find(page(compose), login).single() === compose)
        },
        "keeps the inner button when a clickable row has the same name" to {
            val inner = button("Log in")
            val row = UiNode("android.view.View", clickable = true, bounds = Bounds(0, 0, 9, 9), children = listOf(inner))
            check(Matcher.find(page(row), login).single() === inner)
        },
        "finds a field by hint, by label and by test id" to {
            val byLabel = UiNode("android.widget.EditText", label = "City", editable = true, bounds = Bounds(0, 0, 9, 9))
            val byId = UiNode("android.view.View", resourceId = "com.shop:id/total", bounds = Bounds(0, 0, 9, 9))
            val root = page(field("Email", "a@b.c"), byLabel, byId)
            check(Matcher.find(root, target(Role.FIELD, "Email")).size == 1)
            check(Matcher.find(root, target(Role.FIELD, "City")).single() === byLabel)
            check(Matcher.find(root, target(Role.TEST_ID, "total")).single() === byId)
        },
        "ignores hidden elements" to {
            val hidden = UiNode("android.widget.Button", text = "Log in", visible = false, bounds = Bounds(0, 0, 9, 9))
            check(Matcher.find(page(hidden), login).isEmpty())
        },
        "taps the center exactly once" to {
            val screen = FakeScreen(page(button("Log in", 100)))
            Commands(screen).tap(login, 1000)
            check(screen.taps == listOf(50 to 125))
        },
        "does not repeat a rejected tap" to {
            val screen = FakeScreen(page(button("Log in"))).apply { tapWorks = false }
            expectError("not_injected") { Commands(screen).tap(login, 1000) }
            check(screen.presses == 1 && screen.cancels == 1 && screen.taps.isEmpty())
        },
        "an unconfirmed release is reported as unknown and not repeated" to {
            val screen = FakeScreen(page(button("Log in"))).apply { releaseWorks = false }
            expectError("not_confirmed") { Commands(screen).tap(login, 1000) }
            check(screen.taps.size == 1)
        },
        "waits for a closing form that takes touches without being clickable" to {
            val screen = FakeScreen(null)
            fun closing(time: Long) = page(button("Log in"), layer(label("Phone", 100 + time.toInt())))
            screen.root = closing(0)
            screen.onTime = { screen.root = if (it < 1500) closing(it) else page(button("Log in")) }
            Commands(screen).tap(login, 5000)
            check(screen.time in 1500..1600 && screen.presses == 1 && screen.taps.size == 1) { screen.time }
        },
        "waits for a form that slides aside until it frees the tap point" to {
            val screen = FakeScreen(null)
            screen.onTime = { screen.root = page(button("Log in"), UiNode("android.view.View", bounds = Bounds(it.toInt() / 10, 0, 1000, 2000))) }
            screen.onTime(0)
            Commands(screen).tap(login, 5000)
            check(screen.time in 510..600) { screen.time }
        },
        "waits for a form that fades without moving" to {
            val screen = FakeScreen(page(button("Log in"), layer(label("Phone", 100))))
            screen.onTime = { if (it >= 700) screen.root = page(button("Log in")) }
            Commands(screen).tap(login, 5000)
            check(screen.time in 700..780) { screen.time }
        },
        "a still layer does not block the tap, even next to moving content" to {
            val screen = FakeScreen(null)
            screen.onTime = { screen.root = page(label("Ad", 100 + it.toInt()), button("Log in"), layer()) }
            screen.onTime(0)
            Commands(screen).tap(login, 5000)
            check(screen.time in 800..900 && screen.taps.size == 1) { screen.time }
        },
        "a closing form is noticed behind a still layer" to {
            val screen = FakeScreen(null)
            screen.onTime = {
                val form = if (it < 1500) layer(label("Phone", 100 + it.toInt())) else label("Phone", 1900)
                screen.root = page(button("Log in"), layer(), form, layer())
            }
            screen.onTime(0)
            Commands(screen).tap(login, 5000)
            check(screen.time >= 1500) { screen.time }
        },
        "a layer that never stops moving gets the tap when the time is up" to {
            val screen = FakeScreen(null)
            screen.onTime = { screen.root = page(button("Log in"), layer(label("Ad", 100 + it.toInt() % 900))) }
            screen.onTime(0)
            Commands(screen).tap(login, 3000)
            check(screen.time in 3000..3100 && screen.taps.size == 1) { screen.time }
        },
        "a short timeout still taps under a still layer" to {
            val screen = FakeScreen(page(button("Log in"), layer()))
            Commands(screen).tap(login, 300)
            check(screen.time in 300..400 && screen.taps.size == 1) { screen.time }
        },
        "each tap waits for the layer anew" to {
            val screen = FakeScreen(page(button("Log in"), layer()))
            val commands = Commands(screen)
            commands.tap(login, 5000)
            screen.sleepMs(3000)
            val before = screen.time
            commands.tap(login, 5000)
            check(screen.time - before in 800..900) { screen.time - before }
        },
        "a layer is watched anew after the button was away or disabled" to {
            for (between in listOf(page(layer()), page(button("Log in", enabled = false), layer()))) {
                val screen = FakeScreen(page(button("Log in"), layer()))
                screen.onTime = { screen.root = if (it in 300..1500) between else page(button("Log in"), layer()) }
                Commands(screen).tap(login, 5000)
                check(screen.time >= 2300) { screen.time }
            }
        },
        "a background, own content, a hidden or a small layer do not delay the tap" to {
            val content = UiNode("android.view.View", bounds = Bounds(0, 0, 200, 200))
            val wide = UiNode("android.view.View", clickable = true, description = "Log in", bounds = Bounds(0, 0, 100, 50), children = listOf(content))
            val same = UiNode("android.view.View", bounds = Bounds(0, 0, 100, 50))
            val inside = UiNode("android.view.View", bounds = Bounds(20, 0, 80, 50))
            val aside = UiNode("android.view.View", bounds = Bounds(60, 0, 500, 500))
            val hidden = UiNode("android.view.View", visible = false, bounds = Bounds(0, 0, 1000, 2000))
            for (root in listOf(page(layer(), button("Log in")), page(wide), page(button("Log in"), same, inside, aside, hidden))) {
                val screen = FakeScreen(root)
                Commands(screen).tap(login, 1000)
                check(screen.time < 50) { screen.time }
            }
        },
        "a dialog that opens under the finger does not get the tap" to {
            val screen = FakeScreen(page(button("Log in")))
            screen.onPress = { screen.keyboardTop = 0 }
            expectError("covered") { Commands(screen).tap(login, 200) }
            check(screen.taps.isEmpty())
        },
        "a button that changes or switches off under the finger is not tapped" to {
            for (changed in listOf(button("Log out"), button("Log in", enabled = false))) {
                val screen = FakeScreen(page(button("Log in")))
                screen.refreshed = { screen.root!!.children.single() }
                screen.onPress = { screen.root = page(changed) }
                try { Commands(screen).tap(login, 200) } catch (error: CommandError) {}
                check(screen.presses == 1 && screen.taps.isEmpty())
            }
        },
        "an element found by test id may change its text" to {
            val screen = FakeScreen(page(UiNode("android.widget.Button", text = "10", resourceId = "a:id/timer", bounds = Bounds(0, 0, 9, 9))))
            screen.onPress = { screen.refreshed = { UiNode("android.widget.Button", text = "9", resourceId = "a:id/timer", bounds = Bounds(0, 0, 9, 9)) } }
            Commands(screen).tap(target(Role.TEST_ID, "timer"), 200)
            check(screen.taps.size == 1)
        },
        "a slow check under the finger counts towards a long press" to {
            val screen = FakeScreen(page(button("Log in")))
            screen.refreshed = { if (screen.presses == 1 && screen.cancels == 0) screen.time += 600; it }
            Commands(screen).tap(login, 5000)
            check(screen.presses == 2 && screen.cancels == 1 && screen.taps.size == 1)
        },
        "waits for a button that appears later" to {
            val screen = FakeScreen(page())
            screen.onTime = { if (it >= 300) screen.root = page(button("Log in")) }
            Commands(screen).tap(login, 1000)
            check(screen.taps.size == 1 && screen.time in 300..400)
        },
        "waits until a disabled button is enabled" to {
            val screen = FakeScreen(page(button("Log in", enabled = false)))
            expectError("disabled") { Commands(screen).tap(login, 200) }
            screen.onTime = { if (it >= 500) screen.root = page(button("Log in")) }
            Commands(screen).tap(login, 1000)
            check(screen.taps.size == 1)
        },
        "does not tap a moving button" to {
            val screen = FakeScreen(page(button("Log in")))
            var top = 0
            screen.refreshed = { button("Log in", ++top) }
            expectError("moving") { Commands(screen).tap(login, 200) }
            check(screen.taps.isEmpty())
        },
        "a tap waits for the spring of a form to end, not for its first pause" to {
            fun top(time: Long) = when { time < 200 -> 500 - time.toInt() * 2; time < 280 -> 99; else -> 100 }
            fun at(time: Long, pane: String) = page(UiNode("android.view.View", pane = pane, bounds = Bounds(0, top(time), 1000, 1000),
                children = listOf(button("Log in", top(time)))))
            for ((pane, from) in listOf("Bottom Sheet" to 210L, "" to 0L)) {
                val screen = FakeScreen(at(from, pane))
                screen.time = from
                screen.onTime = { screen.root = at(it, pane) }
                screen.refreshed = { Matcher.find(screen.root!!, login).single() }
                Commands(screen).tap(login, 5000)
                check(screen.taps.single() == 50 to 125 && screen.time in 430..520) { listOf(pane, screen.taps, screen.time) }
            }
            val still = FakeScreen(page(button("Log in")))
            Commands(still).tap(login, 5000)
            check(still.time < 50) { still.time }
            val sheet = UiNode("android.view.View", pane = "Bottom Sheet", bounds = Bounds(0, 40, 1000, 1000))
            val shade = FakeScreen(page(button("Log in"), sheet))
            Commands(shade).tap(login, 5000)
            check(shade.time in 150..200) { shade.time }
            val clock = FakeScreen(page(button("Log in")))
            clock.time = 95
            clock.onTime = { clock.root = page(button("Log in", (it / 100 % 2).toInt())) }
            clock.refreshed = { clock.root!!.children.single() }
            Commands(clock).tap(login, 5000)
            check(clock.taps.size == 1 && clock.time in 1595..1900) { clock.time }
        },
        "a picture is taken again when the element has gone from its place meanwhile" to {
            val screen = FakeScreen(page(button("Log in", 200)))
            screen.refreshed = { old -> screen.root!!.children.singleOrNull { it.text == old.text } }
            val tops = ArrayList<Int>()
            Commands(screen).picture(login, 5000) { tops += it.bounds.top; if (tops.size == 1) screen.root = page(button("Log in", 50)) }
            check(tops == listOf(200, 50)) { tops }
            val covered = FakeScreen(page(button("Log in", 200)))
            covered.keyboardTop = 0
            covered.onTime = { if (it >= 2000) covered.keyboardTop = Int.MAX_VALUE }
            Commands(covered).picture(login, 5000) {}
            check(covered.time in 2000..2100) { covered.time }
            covered.keyboardTop = 0
            covered.onTime = {}
            expectError("covered") { Commands(covered).picture(login, 1000) {} }
        },
        "a touch held back by a window animation lands where the button stops" to {
            val screen = FakeScreen(page(button("Log in", 200)))
            screen.refreshed = { screen.root!!.children.single() }
            screen.onPress = { if (screen.presses == 1) { screen.time += 450; screen.root = page(button("Log in", 50)) } }
            Commands(screen).tap(login, 2000)
            check(screen.taps == listOf(50 to 75)) { screen.taps }
            check(screen.cancels == 1)
        },
        "a quick press on a button that has just moved away is cancelled" to {
            val screen = FakeScreen(page(button("Log in", 200)))
            screen.refreshed = { screen.root!!.children.single() }
            screen.onPress = { if (screen.presses == 1) screen.root = page(button("Log in", 50)) }
            Commands(screen).tap(login, 2000)
            check(screen.taps == listOf(50 to 75) && screen.cancels == 1) { screen.taps }
        },
        "a press held back by Android is repeated once" to {
            for ((held, presses) in listOf(20L to 1, 100L to 2, 450L to 2)) {
                val screen = FakeScreen(page(button("Log in")))
                screen.onPress = { screen.time += held }
                Commands(screen).tap(login, 5000)
                check(screen.presses == presses && screen.cancels == presses - 1 && screen.taps.size == 1) { held }
            }
        },
        "a button that moved first and then held the touch back is still pressed again" to {
            val screen = FakeScreen(page(button("Log in", 200)))
            screen.refreshed = { screen.root!!.children.single() }
            screen.onPress = { if (screen.presses == 1) screen.root = page(button("Log in", 50)) else if (screen.presses == 2) screen.time += 100 }
            Commands(screen).tap(login, 2000)
            check(screen.presses == 3 && screen.cancels == 2 && screen.taps == listOf(50 to 75)) { screen.presses }
        },
        "a slow look at the screen does not pass for a touch held back" to {
            val screen = FakeScreen(page(button("Log in")))
            screen.refreshed = { if (screen.presses > 0) screen.time += 100; it }
            Commands(screen).tap(login, 2000)
            check(screen.presses == 1 && screen.cancels == 0)
        },
        "a button that runs away from every press is never tapped" to {
            val screen = FakeScreen(page(button("Log in")))
            var top = 0
            screen.refreshed = { screen.root!!.children.single() }
            screen.onPress = { top += 100; screen.root = page(button("Log in", top)) }
            expectError("moving") { Commands(screen).tap(login, 300) }
            check(screen.taps.isEmpty() && screen.cancels == screen.presses)
        },
        "a button that shrinks under the finger is still tapped" to {
            val screen = FakeScreen(page(button("Log in")))
            screen.onPress = { screen.refreshed = { UiNode("android.widget.Button", text = "Log in", bounds = Bounds(5, 5, 95, 45), clickable = true) } }
            Commands(screen).tap(login, 1000)
            check(screen.taps.size == 1 && screen.cancels == 0)
        },
        "does not tap through a dialog or a keyboard" to {
            val overlay = UiNode("android.view.View", clickable = true, bounds = Bounds(0, 0, 1000, 2000))
            expectError("covered") { Commands(FakeScreen(page(button("Log in"), overlay))).tap(login, 100) }
            expectError("covered") { Commands(FakeScreen(page(button("Log in", 900))).apply { keyboardTop = 800 }).tap(login, 100) }
        },
        "two equal buttons are an error, not a random tap" to {
            val screen = FakeScreen(page(button("Log in"), button("Log in", 100)))
            expectError("ambiguous") { Commands(screen).tap(login, 100) }
            check(screen.taps.isEmpty())
        },
        "a check accepts a title and a tab with the same text, a tap does not" to {
            val root = page(label("Listings"), button("Listings", 60), button("Listings", 200))
            Commands(FakeScreen(root)).check(target(Role.TEXT, "Listings"), State.VISIBLE, 50)
            expectError("ambiguous") { Commands(FakeScreen(root)).tap(target(Role.BUTTON, "Listings"), 50) }
            expectError("not_found") { Commands(FakeScreen(root)).check(target(Role.TEXT, "Profile"), State.VISIBLE, 50) }
        },
        "a missing button names similar ones and shows the screen" to {
            val error = expectError("not_found") {
                Commands(FakeScreen(page(field("Email"), button("Log in to the account")))).tap(login, 100)
            }
            check(error.similar == listOf("Log in to the account")) { error.similar }
            check(error.screen == listOf("field  \"Email\" = \"\"", "button \"Log in to the account\"")) { error.screen }
        },
        "fill reads the value back" to {
            val screen = FakeScreen(page(field("Email")))
            screen.refreshed = { field("Email", "anna@test.com") }
            Commands(screen).fill(target(Role.FIELD, "Email"), "anna@test.com", 100)
            check(screen.written == "anna@test.com")
            screen.refreshed = { field("Email", "anna") }
            expectError("not_applied") { Commands(screen).fill(target(Role.FIELD, "Email"), "anna@test.com", 100) }
        },
        "a password never reaches the screen description" to {
            check(Matcher.describe(page(field("Password", "secret", password = true))) == listOf("field  \"Password\" = \"******\""))
        },
        "the point names the text under it and the button around it" to {
            val caption = UiNode("android.widget.TextView", text = "Log in", bounds = Bounds(10, 10, 60, 40))
            val button = UiNode("android.view.View", bounds = Bounds(0, 0, 100, 50), clickable = true, children = listOf(caption))
            val cover = UiNode("android.view.View", resourceId = "shop:id/cover", bounds = Bounds(0, 0, 1000, 2000))
            val screen = page(button, field("Email", top = 100), cover)
            check(Locators.at(screen, 20, 20) == listOf(caption, button))
            check(Locators.at(screen, 80, 20) == listOf(button))
            check(Locators.at(screen, 20, 120).single().hint == "Email")
            check(Locators.at(screen, 20, 900) == listOf(cover))
            check(Locators.at(screen, 5000, 20).isEmpty())
            check(Locators.of(screen, button).first() == login)
            check(Commands(FakeScreen(screen)).inspect(20, 120).single().second.first() == target(Role.FIELD, "Email"))
            expectError("no_screen") { Commands(FakeScreen(null)).inspect(1, 1) }
        },
        "a suggested locator finds this element and nothing else" to {
            fun heart(top: Int) = UiNode("android.widget.Button", bounds = Bounds(60, top, 100, top + 50), clickable = true)
            fun card(price: String, top: Int) = UiNode("android.view.View", bounds = Bounds(0, top, 100, top + 50), clickable = true,
                children = listOf(label("Kia", top), label(price, top), heart(top)))
            val cards = (0..3).map { card("${it + 1}00 USD", it * 50) }
            val twins = listOf(button("Yes", 1000), button("Yes", 1100))
            val sheet = UiNode("android.view.View", pane = "Brands", bounds = Bounds(0, 1500, 1000, 2000), children = listOf(button("Close", 1500)))
            val screen = page(list(*cards.toTypedArray()), *twins.toTypedArray(), button("Close", 1200), sheet, field("Price", "100", top = 1300))
            val all = ArrayList<UiNode>()
            screen.walk { if (Locators.at(screen, it.bounds.centerX, it.bounds.centerY).isNotEmpty() || it.clickable) all.add(it) }
            for (node in all) for (target in Locators.of(screen, node))
                check(Matcher.find(screen, target).single() === node) { target }
            fun best(node: UiNode) = Locators.of(screen, node).first()
            val price = Target(Role.TEXT, "300 USD")
            check(best(cards[2]) == Target(Role.BUTTON, has = listOf(price))) { best(cards[2]) }
            check(best(cards[2].children[2]).inside?.has == listOf(price)) { best(cards[2].children[2]) }
            check(best(cards[2].children[0]) == Target(Role.TEXT, "Kia", inside = best(cards[2]).copy(role = Role.ITEM))) { best(cards[2].children[0]) }
            check(best(sheet.children[0]) == Target(Role.BUTTON, "Close", inside = Target(Role.SHEET, "Brands"))) { best(sheet.children[0]) }
            check(Locators.of(screen, twins[1]) == listOf(Target(Role.BUTTON, "Yes", index = 1))) { Locators.of(screen, twins[1]) }
        },
        "a nameless switch is suggested by the text next to it, not by a number" to {
            fun line(name: String, top: Int) = arrayOf(label(name, top), UiNode("android.view.View", checkable = true, clickable = true, bounds = Bounds(900, top, 950, top + 50)))
            val screen = page(label("Options", 0), *line("Hatch", 60), *line("Roof", 120))
            val roof = screen.children.last()
            val two = page(label("News"), UiNode("android.widget.TextView", text = "Hatch", bounds = Bounds(500, 0, 600, 50)), line("", 0)[1], line("", 60)[1])
            check(Locators.of(two, two.children[2]).first() == Target(Role.SWITCH, near = row("Hatch"))) { Locators.of(two, two.children[2]) }
            check(Locators.of(screen, roof) == listOf(Target(Role.SWITCH, near = row("Roof")), Target(Role.SWITCH, index = 1))) { Locators.of(screen, roof) }
        },
        "a checkbox is not a switch, and what has no name in Android is both" to {
            val agree = UiNode("android.widget.CheckBox", text = "I agree", checkable = true, clickable = true)
            val sound = UiNode("android.widget.Switch", text = "Sound", checkable = true, clickable = true, bounds = Bounds(0, 100, 50, 150))
            val screen = page(agree, sound, button("Yes", 200))
            check(Locators.of(screen, agree).first() == target(Role.CHECKBOX, "I agree")) { Locators.of(screen, agree) }
            check(Locators.of(screen, sound).first() == target(Role.SWITCH, "Sound")) { Locators.of(screen, sound) }
            for ((role, own) in listOf(Role.CHECKBOX to agree, Role.SWITCH to sound)) {
                check(Matcher.find(screen, Target(role)) == listOf(own))
                check(Matcher.find(screen, target(role, own.text)) == listOf(own))
                val other = if (own === agree) sound else agree
                check(Matcher.find(screen, target(role, other.text)).isEmpty() && Matcher.find(screen, target(role, "Yes")).isEmpty())
                check(Matcher.find(page(switch(true)), target(role, "Sound")).size == 1)
            }
            check(Matcher.describe(screen) == listOf("checkbox \"I agree\"", "switch \"Sound\"", "button \"Yes\"")) { Matcher.describe(screen) }
            val web = page(UiNode("android.widget.CheckBox", description = "Express", clickable = true), button("Yes", 200))
            check(Locators.of(web, web.children[0]).first() == target(Role.CHECKBOX, "Express")) { Locators.of(web, web.children[0]) }
            check(Matcher.find(web, Target(Role.CHECKBOX)).single() === web.children[0])
            expectError("not_checkable") { Commands(FakeScreen(web)).setChecked(target(Role.CHECKBOX, "Express"), true, 0) }
        },
        "an element tells whether it is checked only when Android knows it" to {
            fun checked(node: UiNode): List<Any?> {
                val request = mapOf("id" to 1, "command" to "find_all", "target" to mapOf("role" to "checkbox"))
                return (Requests(FakeScreen(page(node))).answer(Request(request))["elements"] as List<*>).map { (it as Map<*, *>)["checked"] }
            }
            check(checked(switch(true)) == listOf(true) && checked(switch(false)) == listOf(false))
            check(checked(UiNode("android.widget.CheckBox", description = "Express", clickable = true)) == listOf(null))
        },
        "two fingers go apart or together around the middle of the element" to {
            val map = UiNode("android.view.View", description = "Map", bounds = Bounds(0, 0, 1000, 400))
            val screen = FakeScreen(page(map))
            Commands(screen).pinch(target(Role.ICON, "Map"), 2.0, 400, 1000)
            Commands(screen).pinch(target(Role.ICON, "Map"), 0.5, 400, 1000)
            check(screen.pinches == listOf(listOf(500, 200, -175, 70, -350, 140), listOf(500, 200, -350, 140, -175, 70))) { screen.pinches }
            Commands(screen).pinch(null, 2.0, 400, 1000)
            check(screen.pinches.last().take(2) == listOf(500, 1000)) { screen.pinches }
        },
        "a pinch goes past a button that lies over the element" to {
            val map = UiNode("android.view.View", description = "Map", bounds = Bounds(0, 0, 1000, 1000))
            val zoom = UiNode("android.widget.Button", text = "+", clickable = true, bounds = Bounds(800, 100, 900, 200))
            val screen = FakeScreen(page(map, zoom))
            Commands(screen).pinch(target(Role.ICON, "Map"), 0.5, 400, 1000)
            check(screen.pinches.single() == listOf(500, 500, 350, 350, 175, 175)) { screen.pinches }
        },
        "a pinch that cannot be made is explained" to {
            for (scale in listOf(1.0, 0.0, -2.0, 11.0, Double.NaN)) {
                expectError("bad_scale") { Commands(FakeScreen(page(label("Map")))).pinch(null, scale, 400, 1000) }
            }
            val screen = FakeScreen(page(label("Map")))
            screen.sent = Sent.REFUSED
            expectError("not_injected") { Commands(screen).pinch(null, 2.0, 400, 1000) }
        },
        "a notification is waited for and opened" to {
            val screen = FakeScreen(page())
            val opened = ArrayList<String>()
            fun note(title: String, text: String, works: Boolean = true) = Note(title, text) { opened.add(title); works }
            screen.notes = null
            screen.onTime = { screen.notes = if (it < 300) null else if (it < 900) emptyList() else listOf(note("Newer", "Order 5  ready"), note("Older", "Order 5 ready"), note("Sale", "")) }
            Commands(screen).openNotification("com.shop", "order 5 READY", 2000)
            check(opened == listOf("Newer")) { opened }
            check(Commands(screen).notification("com.shop", "sale", 0).title == "Sale")
            val error = expectError("no_notification") { Commands(screen).notification("com.shop", "Discount", 500) }
            check("Sale: " in error.screen) { error.screen }
            screen.onTime = {}
            screen.notes = listOf(note("Newer", "", works = false))
            expectError("not_openable") { Commands(screen).openNotification("com.shop", "Newer", 0) }
            screen.notes = null
            expectError("notifications_failed") { Commands(screen).notifications("com.shop") }
        },
        "a touch is recorded as a tap on the button and not on its caption" to {
            val caption = label("Log in")
            val person = Person(page(UiNode("android.view.View", bounds = Bounds(0, 0, 100, 50), clickable = true, children = listOf(caption)), label("Price", 100)))
            person.touch(20, 20)
            val tap = person.act()
            check(tap.kind == "tap" && tap.app == "com.shop" && !tap.again && !tap.inList) { tap.kind }
            check(tap.locators.first() == Target(Role.BUTTON, "Log in")) { tap.locators }
            person.touch(20, 120)
            check(person.act().locators.first() == Target(Role.TEXT, "Price"))
            person.root = page(UiNode("android.view.View", resourceId = "a:id/row", bounds = Bounds(0, 0, 1000, 100), children = listOf(label("Price"))),
                UiNode("android.view.View", resourceId = "a:id/row", bounds = Bounds(0, 1200, 1000, 1300)))
            person.touch(500, 80)
            check(person.act().locators.isEmpty())
            person.touch(500, 900)
            person.act().let { check(it.kind == "tap" && it.locators.isEmpty() && it.point == 500 to 900) }
        },
        "a finger that stays is a long press, and one that trembles is still a tap" to {
            val person = Person(page(button("Log in")))
            person.touch(20, 20, ms = 399)
            check(person.act().kind == "tap")
            person.touch(20, 20, ms = 400)
            person.act().let { check(it.kind == "long_press" && it.locators.first().name == "Log in") }
            person.touch(20, 20, toX = 28, toY = 28)
            check(person.act().kind == "tap")
            person.touch(20, 20, toX = 33)
            check(person.act().kind == "swipe")
        },
        "a tap belongs to the screen before the answer of the app" to {
            val person = Person(page(button("Log in")))
            person.hold(20 to 20)
            person.hold()
            person.root = page(button("Log out"))
            check(person.act().locators.first().name == "Log in")
            person.hold(20 to 20)
            person.root = page(button("Retry"))
            person.hold()
            check(person.act().locators.first().name == "Retry")
        },
        "two quick touches in one place are a double tap" to {
            val person = Person(page(button("Photo"), button("Name", 500)))
            fun quick(x: Int, y: Int, pause: Long): Boolean {
                person.hold(x to y)
                person.hold(ms = pause)
                return person.act().again
            }
            check(listOf(quick(20, 20, 300), quick(30, 30, 300), quick(20, 20, 301), quick(20, 20, 100)) == listOf(false, true, false, false))
            check(!quick(20, 510, 100))
        },
        "moving a page is a scroll, and pulling it or moving something else is a swipe" to {
            val card = UiNode("android.view.View", description = "Map", bounds = Bounds(0, 1700, 1000, 1900))
            val photos = rows(Bounds(0, 0, 1000, 300), setOf(Direction.RIGHT), "com.shop:id/photos", label("Photo"))
            val banners = rows(Bounds(0, 300, 1000, 400), setOf(Direction.RIGHT), "", label("Sale", 300))
            val list = rows(Bounds(0, 400, 1000, 1700), setOf(Direction.DOWN), "", button("Item", 500))
            val person = Person(page(photos, banners, list, card))
            fun move(x: Int, y: Int, toX: Int, toY: Int) = person.touch(x, y, toX, toY).let { person.act() }
            move(500, 1500, 520, 600).let { check(it.kind == "scroll" && it.direction == Direction.DOWN) }
            move(500, 600, 500, 700).let { check(it.kind == "swipe" && it.direction == Direction.DOWN && it.locators.isEmpty()) }
            person.root = page(rows(Bounds(0, 400, 1000, 1700), setOf(Direction.UP)))
            move(500, 1500, 520, 600).let { check(it.kind == "scroll" && it.direction == Direction.DOWN) }
            person.root = page(photos, banners, list, card)
            move(800, 100, 200, 100).let { check(it.kind == "scroll" && it.direction == Direction.RIGHT) }
            person.root = page(photos, rows(Bounds(0, 300, 1000, 350), setOf(Direction.RIGHT), "com.shop:id/small"), list, card)
            move(800, 320, 200, 320).let { check(it.kind == "swipe" && it.direction == Direction.LEFT && it.locators.first().name == "com.shop:id/small") }
            move(800, 1800, 200, 1800).let { check(it.kind == "swipe" && it.locators.first() == Target(Role.ICON, "Map")) }
            person.touch(20, 520)
            check(person.act().inList)
            val down = setOf(Direction.DOWN)
            fun nested(top: Int) = page(rows(Bounds(0, 0, 1000, 2000), down, "", rows(Bounds(0, top, 1000, 2000), down, "com.shop:id/inner")))
            person.root = nested(900)
            move(500, 1500, 500, 1000).let { check(it.kind == "scroll") }
            person.root = nested(1100)
            move(500, 1500, 500, 1000).let { check(it.kind == "swipe" && it.locators.first().name == "com.shop:id/inner") }
        },
        "gestures of the system are keys" to {
            val person = Person(page(rows(Bounds(0, 0, 1000, 2000), setOf(Direction.RIGHT, Direction.DOWN))))
            person.touch(5, 900, 300, 950)
            check(person.act().key == "back")
            person.touch(990, 900, 700, 950)
            check(person.act().key == "back")
            person.touch(500, 1990, 500, 1000)
            check(person.act().key == "home")
            person.touch(100, 900, 400, 900)
            check(person.act().kind != "press")
            val old = Person(page(), backGesture = false)
            old.touch(5, 900, 300, 950)
            check(old.act().kind == "swipe")
            old.over = { _, _ -> Over(false, "com.android.systemui:id/back") }
            old.touch(300, 1950)
            check(old.act().key == "back")
            old.over = { _, _ -> Over(false, "com.android.systemui:id/recent_apps") }
            old.touch(700, 1950)
            old.act().let { check(it.kind == "tap" && it.locators.isEmpty()) }
        },
        "typing on the keyboard becomes the value of the field" to {
            val person = Person(page(field("Email"), field("Password", password = true, top = 100), button("Log in", 200)))
            fun type(vararg nodes: UiNode) = person.touch(500, 1500) { person.root = page(*nodes) }
            person.over = { _, y -> if (y > 1000) Over(true, "key_pos_0_1") else null }
            type(field("Email", "a"), field("Password", password = true, top = 100), button("Log in", 200))
            type(field("Email", "anna"), field("Password", password = true, top = 100), button("Log in", 200))
            check(person.recorder.take().isEmpty())
            person.touch(20, 120)
            person.recorder.take().let { (fill, tap) ->
                check(fill.kind == "fill" && fill.locators.first() == Target(Role.FIELD, "Email") && fill.text == "anna") { fill.locators }
                check(tap.locators.first() == Target(Role.FIELD, "Password"))
            }
            type(field("Email", "anna"), field("Password", "•••", true, 100), button("Log in", 200))
            person.over = { _, _ -> Over(true, "com.google.android.inputmethod.latin:id/key_pos_ime_action") }
            person.touch(900, 1900)
            val rest = person.recorder.finish()
            check(rest.map { it.kind } == listOf("fill", "press") && rest[0].text == null && rest[1].key == "enter") { rest.map { it.kind } }
            check(person.recorder.finish().isEmpty())
            person.touch(900, 1900) { person.keyboard = true }
            check(person.recorder.finish().isEmpty())
        },
        "the back gesture over an open keyboard hides it" to {
            val person = Person(page(field("Email")))
            person.over = { _, y -> if (y > 1000) Over(true, "") else null }
            person.touch(500, 1500) { person.root = page(field("Email", "a")) }
            person.keyboard = true
            person.touch(5, 1500, 300, 1500)
            check(person.recorder.take().map { it.key ?: it.kind } == listOf("fill", "hide_keyboard"))
            person.over = { _, _ -> Over(true, "android:id/input_method_nav_back") }
            person.touch(150, 1950)
            check(person.act().key == "hide_keyboard")
        },
        "a password is not written when its text is shown" to {
            val person = Person(page(field("Password", password = true)))
            person.recorder.look()
            person.root = page(field("Password"))
            person.over = { _, _ -> Over(true, "key_pos_0_1") }
            person.touch(500, 1500) { person.root = page(field("Password", "secret1")) }
            person.recorder.finish().single().let { check(it.kind == "fill" && it.text == null) { it.text ?: "" } }
        },
        "text typed before Enter belongs to the page where it was typed" to {
            val person = Person(page(field("Email")))
            person.keyboard = true
            person.over = { _, y -> if (y > 1900) Over(true, "key_pos_ime_action") else if (y > 1000) Over(true, "key_pos_0_1") else null }
            person.touch(500, 1500) { person.root = page(field("Email", "anna")) }
            person.touch(900, 1950) { person.root = page(field("City", "Berlin"), button("Next", 100)); person.keyboard = false }
            person.touch(5, 900, 300, 950)
            val acts = person.recorder.take()
            check(acts.map { it.text ?: it.key } == listOf("anna", "enter", "back")) { acts.map { it.text ?: it.key ?: it.kind } }
        },
        "text of a page that closed by itself is kept" to {
            val person = Person(page(field("Code")))
            person.over = { _, y -> if (y > 1000) Over(true, "key_pos_0_1") else null }
            person.touch(500, 1500) { person.root = page(field("Code", "12")) }
            person.recorder.look()
            person.root = page(field("Code", ""))
            person.recorder.look()
            person.root = page(field("Name"))
            person.keyboard = true
            person.touch(500, 1500) { person.root = page(field("Name", "Anna")) }
            person.keyboard = false
            person.touch(20, 20)
            val acts = person.recorder.take()
            check(acts.map { it.text ?: it.kind } == listOf("12", "Anna", "tap")) { acts.map { it.text ?: it.kind } }
        },
        "Enter of an unknown keyboard is known by the closed keyboard" to {
            for (closes in listOf(true, false)) {
                val person = Person(page(field("Search")))
                person.keyboard = true
                person.over = { _, y -> if (y > 1000) Over(true, "") else null }
                person.touch(500, 1500) { person.root = page(field("Search", "kia")) }
                person.touch(900, 1950) { person.root = page(field("Search", "")); person.keyboard = !closes }
                person.recorder.look()
                person.touch(500, 900)
                val acts = person.recorder.take().map { it.text ?: it.key ?: it.kind }
                check(acts == if (closes) listOf("kia", "enter", "tap") else listOf("kia", "tap")) { acts }
            }
        },
        "Enter is kept when the next page opens the keyboard again" to {
            for (isNewPage in listOf(true, false)) {
                val person = Person(page(field("Email"), field("Name")))
                person.keyboard = true
                person.over = { _, y -> if (y > 1900) Over(true, "key_pos_ime_action") else Over(true, "key_pos_0_1") }
                person.touch(500, 1500) { person.root = page(field("Email", "anna"), field("Name")) }
                person.touch(900, 1950) { person.root = if (isNewPage) page(field("Code")) else page(field("Name"), field("City")) }
                val typed = if (isNewPage) "Code" else "Name"
                person.touch(500, 1500) { person.root = page(field(typed, "77")) }
                val acts = person.recorder.finish().map { it.text ?: it.key }
                check(acts == if (isNewPage) listOf("anna", "enter", "77") else listOf("anna", "77")) { acts }
            }
        },
        "typed and erased text is not written" to {
            val person = Person(page(field("Search")))
            person.over = { _, _ -> Over(true, "key_pos_0_1") }
            person.touch(500, 1500) { person.root = page(field("Search", "ab")) }
            person.recorder.look()
            person.touch(500, 1500) { person.root = page(field("Search", "")) }
            check(person.recorder.finish().isEmpty())
        },
        "the gesture is Back when the app has closed the keyboard itself" to {
            val person = Person(page(field("Code")))
            person.keyboard = true
            person.over = { _, y -> if (y > 1000) Over(true, "key_pos_0_1") else null }
            person.touch(500, 1500) { person.root = page(field("Code", "12")) }
            person.keyboard = false
            person.touch(5, 900, 300, 950)
            val acts = person.recorder.take().map { it.text ?: it.key }
            check(acts == listOf("12", "back")) { acts }
        },
        "the shade with notifications of other apps stays out of the test" to {
            val person = Person(page(rows(Bounds(0, 0, 1000, 2000), setOf(Direction.UP)), button("Private")))
            person.over = { _, y -> if (y < 100) Over(false, "") else null }
            person.touch(500, 10, 500, 900)
            check(person.recorder.take().isEmpty())
            person.app = "com.android.systemui"
            person.touch(500, 500, 500, 900)
            check(person.recorder.take().isEmpty())
            person.over = { _, y -> if (y > 1000) Over(true, "key_pos_0_1") else null }
            person.touch(20, 20)
            person.root = page(field("Reply"))
            person.touch(500, 1500) { person.root = page(field("Reply", "private")) }
            check(person.recorder.finish().isEmpty())
        },
        "only the password among fields without names of their own is hidden" to {
            fun login(first: String, second: String, isHidden: Boolean) = page(
                UiNode("android.widget.EditText", text = first, bounds = Bounds(0, 0, 100, 50), editable = true, children = listOf(UiNode("android.widget.TextView", text = "Login"))),
                UiNode("android.widget.EditText", text = second, bounds = Bounds(0, 100, 100, 150), editable = true, password = isHidden),
            )
            val person = Person(login("", "", true))
            person.over = { _, _ -> Over(true, "key_pos_0_1") }
            person.recorder.look()
            person.root = login("", "", false)
            person.fresh = { old -> login("anna", "secret1", false).children.first { it.bounds.top == old.bounds.top } }
            person.touch(500, 1500)
            val acts = person.recorder.finish().map { it.text }
            check(acts == listOf("anna", null)) { acts }
        },
        "a field called a password is one even with its text shown from the start" to {
            for (name in listOf("Password", "Enter Password", "Parola", "\u043F\u0430\u0440\u043E\u043B\u044C")) {
                val person = Person(page(field(name)))
                person.over = { _, _ -> Over(true, "key_pos_0_1") }
                person.touch(500, 1500) { person.root = page(field(name, "qwerty")) }
                check(person.recorder.finish().single().text == null) { name }
            }
        },
        "text goes before Enter on a keyboard without names too" to {
            val person = Person(page(field("Email")))
            person.keyboard = true
            person.over = { _, _ -> Over(true, "") }
            person.touch(500, 1500) { person.root = page(field("Email", "a@b.c")) }
            person.touch(900, 1950) { person.root = page(field("Code")) }
            person.touch(500, 1500) { person.root = page(field("Code", "77")) }
            val acts = person.recorder.finish().map { it.text ?: it.key }
            check(acts == listOf("a@b.c", "enter", "77")) { acts }
        },
        "the Back button over a keyboard only hides it" to {
            val person = Person(page(field("Email")))
            person.over = { _, _ -> Over(false, "com.android.systemui:id/back") }
            person.keyboard = true
            person.touch(100, 1980)
            person.keyboard = false
            person.touch(100, 1980)
            val keys = person.recorder.take().map { it.key }
            check(keys == listOf("hide_keyboard", "back")) { keys }
        },
        "two fingers are a pinch" to {
            val person = Person(page(UiNode("android.view.View", description = "Map", bounds = Bounds(0, 0, 1000, 1000))))
            fun pinch(from: Int, to: Int) {
                person.hold(500 to 500)
                person.hold(500 to 500, 500 + from to 500)
                person.hold(500 to 500, 500 + to to 500)
                person.hold(500 to 500)
                person.hold()
            }
            pinch(100, 250)
            person.act().let { check(it.kind == "pinch" && it.scale == 2.5 && it.locators.first().name == "Map") { "${it.kind} ${it.scale}" } }
            pinch(100, 110)
            check(person.recorder.take().isEmpty())
        },
        "fingers are followed through the raw events of the sensor" to {
            val fingers = Fingers()
            fun frame(vararg events: List<Int>): List<Pair<Int, Int>>? {
                for ((code, value) in events) check(fingers.event(3, code, value) == null)
                return fingers.event(0, 0, 0)
            }
            check(frame(listOf(57, 7), listOf(53, 10), listOf(54, 20)) == listOf(10 to 20))
            check(frame(listOf(47, 1), listOf(57, 8), listOf(53, 30), listOf(54, 40)) == listOf(10 to 20, 30 to 40))
            check(frame(listOf(47, 0), listOf(57, -1)) == listOf(30 to 40))
            check(frame(listOf(47, 1), listOf(57, -1)) == emptyList<Any>())
            // The sensor does not repeat a place that is the same as the last time.
            check(frame(listOf(47, 0), listOf(57, 9), listOf(54, 25)) == listOf(10 to 25))
            check(fingers.event(1, 330, 1) == null && fingers.event(0, 2, 0) == null)
        },
        "touchscreens are found among other devices" to {
            val listing = """
                add device 1: /dev/input/event2
                  name:     "fts"
                    ABS (0003): ABS_MT_SLOT           : value 0, min 0, max 9, fuzz 0, flat 0, resolution 0
                                ABS_MT_POSITION_X     : value 0, min 0, max 1343, fuzz 0, flat 0, resolution 0
                                ABS_MT_POSITION_Y     : value 0, min 0, max 2991, fuzz 0, flat 0, resolution 0
                  input props:
                    INPUT_PROP_DIRECT
                add device 2: /dev/input/event1
                  name:     "touchpad"
                                ABS_MT_POSITION_X     : value 0, min 0, max 10, fuzz 0, flat 0, resolution 0
                                ABS_MT_POSITION_Y     : value 0, min 0, max 10, fuzz 0, flat 0, resolution 0
                add device 3: /dev/input/event0
                  name:     "gpio_keys"
            """.trimIndent()
            check(Fingers.screens(listing) == listOf(Triple("/dev/input/event2", 1343, 2991))) { Fingers.screens(listing) }
        },
        "a place on the sensor is found on a turned screen" to {
            check((0..3).map { Fingers.onScreen(0.1, 0.2, it, 1001, 1001) } == listOf(100 to 200, 200 to 900, 900 to 800, 800 to 100)) {
                (0..3).map { Fingers.onScreen(0.1, 0.2, it, 1001, 1001) }
            }
        },
        "check hidden waits until the element is gone" to {
            val screen = FakeScreen(page(label("Loading")))
            screen.onTime = { if (it >= 200) screen.root = page() }
            Commands(screen).check(target(Role.TEXT, "Loading"), State.HIDDEN, 1000)
            expectError("still_visible") { Commands(FakeScreen(page(label("Loading")))).check(target(Role.TEXT, "Loading"), State.HIDDEN, 50) }
        },
    )
    var failed = 0
    for ((name, test) in tests) try { test(); println("ok    $name") } catch (error: Throwable) { failed++; println("FAIL  $name: $error") }
    println("${tests.size - failed} of ${tests.size} passed")
    if (failed > 0) System.exit(1)
}
