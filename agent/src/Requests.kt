package dev.rocket.agent

import java.util.Base64

/** A command as plain values. Remembers what was asked for: a field nobody reads is a field the agent does not know. */
class Request(private val fields: Map<*, *>) {
    private val seen = HashSet<Any?>()
    val unread get() = fields.keys - seen

    private fun get(name: String): Any? { seen.add(name); return fields[name] }
    private fun need(name: String) = get(name) ?: throw IllegalArgumentException("The command needs $name")

    fun has(name: String) = get(name) != null
    fun text(name: String) = need(name) as String
    fun flag(name: String) = need(name) as Boolean
    fun number(name: String) = need(name) as Number
    fun part(name: String) = (get(name) as Map<*, *>?)?.let { Request(it) }
    fun parts(name: String) = (get(name) as List<*>?).orEmpty().map { Request(it as Map<*, *>) }
}

/** Turns requests into commands and results into answers. The words are listed in protocol/examples.jsonl. */
class Requests(private val screen: Screen) {
    private val commands = Commands(screen)

    fun answer(request: Request): Map<String, Any?> {
        val start = System.nanoTime()
        commands.resetStats()
        val result = try {
            run(request) + mapOf("ok" to true)
        } catch (error: CommandError) {
            mapOf("ok" to false, "error" to error.code, "message" to error.message,
                "similar" to error.similar, "screen" to error.screen, "actual" to error.actual)
        } catch (error: Exception) {
            mapOf("ok" to false, "error" to "internal", "message" to error.toString())
        }
        val stats = commands.stats
        val times = mapOf("agent_ms" to ms(System.nanoTime() - start), "read_ms" to ms(stats.readNs),
            "match_ms" to ms(stats.matchNs), "reads" to stats.reads, "nodes" to stats.nodes)
        return known(mapOf("id" to request.number("id").toLong()) + result + times)
    }

    private fun run(request: Request): Map<String, Any?> {
        val command = request.text("command")
        val timeout = if (request.has("timeout_ms")) request.number("timeout_ms").toLong() else 5000L
        val target = request.part("target")?.let { target(it) }
        fun wanted() = target ?: throw IllegalArgumentException("The command needs a target")
        fun direction() = Direction.of(request.text("direction"))
        fun distance() = request.number("distance").toDouble()
        fun duration() = request.number("duration_ms").toLong()
        fun image(bytes: ByteArray?) = bytes ?: throw CommandError("no_screen", "Android did not give a screenshot")
        when (command) {
            "snapshot" -> return mapOf("screen" to commands.snapshot())
            "find" -> return mapOf("element" to element(commands.find(wanted(), timeout)))
            "find_all" -> return mapOf("elements" to commands.findAll(wanted()).map { element(it) })
            "read_all" -> return mapOf("elements" to commands.readAll(wanted(), timeout).map { element(it) })
            "appears" -> return mapOf("appeared" to commands.appears(wanted(), timeout))
            "inspect" -> return mapOf("elements" to commands.inspect(request.number("x").toInt(), request.number("y").toInt()).map { (node, targets) ->
                element(node) + mapOf("password" to node.password, "locators" to targets.map { fields(it) })
            })
            "tap" -> {
                val times = if (request.has("times")) request.number("times").toInt() else 1
                val hold = if (request.has("hold_ms")) request.number("hold_ms").toLong() else 0L
                val bounds = commands.tap(wanted(), timeout, times, hold).bounds
                return mapOf("point" to listOf(bounds.centerX, bounds.centerY))
            }
            "fill" -> commands.fill(wanted(), request.text("text"), timeout)
            "type" -> commands.type(wanted(), request.text("text"), timeout)
            "set_checked" -> commands.setChecked(wanted(), request.flag("checked"), timeout)
            "check" -> commands.check(wanted(), State.of(request.text("state")), timeout,
                if (request.has("text")) request.text("text") else "", if (request.has("count")) request.number("count").toInt() else 0)
            "swipe" -> commands.swipe(target, direction(), distance(), duration(), timeout)
            "pinch" -> commands.pinch(target, request.number("scale").toDouble(), duration(), timeout)
            "scroll" -> return mapOf("moved" to commands.scroll(target, direction(), distance(), timeout))
            "wait_still" -> commands.waitStill(timeout)
            "scroll_to_end" -> commands.scrollToEnd(target, direction(), timeout)
            "scroll_to" -> commands.scrollTo(wanted(), direction(), timeout)
            "press" -> commands.pressKey(request.text("key"))
            "hide_keyboard" -> commands.hideKeyboard(timeout)
            "current_app" -> return mapOf("app" to screen.currentApp())
            "capture" -> {
                val picture = when {
                    request.has("preview") && request.flag("preview") -> image(screen.preview())
                    target == null -> image(screen.picture(null))
                    else -> commands.picture(target, timeout) { image(screen.picture(it)) }
                }
                return mapOf("image" to Base64.getEncoder().encodeToString(picture))
            }
            "notifications" -> return mapOf("notifications" to commands.notifications(request.text("app")).map { mapOf("title" to it.title, "text" to it.text) })
            "check_notification" -> commands.notification(request.text("app"), request.text("text"), timeout)
            "open_notification" -> commands.openNotification(request.text("app"), request.text("text"), timeout)
            "touches" -> return mapOf("acts" to screen.touches(request.flag("watch")).map { act(it) })
            "get_clipboard" -> return mapOf("clipboard" to screen.getClipboard())
            "set_clipboard" -> screen.setClipboard(request.text("text"))
            else -> throw CommandError("unknown_command", "Unknown command: $command")
        }
        return emptyMap()
    }

    private fun target(part: Request): Target = Target(
        role = Role.of(part.text("role")),
        name = if (part.has("name")) part.text("name") else null,
        exact = !part.has("exact") || part.flag("exact"),
        has = part.parts("has").map { target(it) },
        inside = part.part("inside")?.let { target(it) },
        near = part.part("near")?.let { target(it) },
        any = part.parts("any").map { target(it) },
        index = if (part.has("index")) part.number("index").toInt() else null,
    ).also { require(part.unread.isEmpty()) { "Unknown words in a target: ${part.unread}" } }

    private fun fields(target: Target): Map<String, Any?> = known(mapOf(
        "role" to target.role.wire, "name" to target.name, "has" to target.has.map { fields(it) }.ifEmpty { null },
        "inside" to target.inside?.let { fields(it) }, "near" to target.near?.let { fields(it) }, "index" to target.index,
    ))

    private fun act(act: Act) = known(mapOf(
        "do" to act.kind, "app" to act.app, "locators" to act.locators.map { fields(it) }, "point" to act.point?.toList(),
        "direction" to act.direction?.name?.lowercase(), "key" to act.key, "scale" to act.scale, "text" to act.text,
        "again" to act.again, "in_list" to act.inList,
    ))

    private fun element(node: UiNode) = known(mapOf(
        "text" to Matcher.innerText(node), "value" to if (node.password) null else node.text,
        "enabled" to node.enabled, "checked" to if (node.checkable) node.checked else null,
        "bounds" to listOf(node.bounds.left, node.bounds.top, node.bounds.right, node.bounds.bottom),
    ))

    private fun known(fields: Map<String, Any?>) = fields.filterValues { it != null }

    private fun ms(ns: Long) = Math.round(ns / 1000.0) / 1000.0
}
