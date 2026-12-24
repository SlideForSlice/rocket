package dev.rocket.agent

import com.google.gson.Gson
import java.io.File
import kotlin.system.exitProcess

/** Every example of a command must be fully understood by the agent, and commands of the core must be unknown to it. */
fun main(arguments: Array<String>) {
    val examples = File(arguments[0]).readLines().map { Gson().fromJson(it, Map::class.java) }
    var failed = 0
    for (example in examples) {
        val fields = example["request"] as Map<*, *>
        val request = Request(fields + ("id" to 1))
        val screen = FakeScreen(page(label("Log in"), label("Photo", 60)))
        val answer = Requests(screen).answer(request)
        val problem = when {
            example["by"] == "core" -> if (answer["error"] == "unknown_command") null else "the agent took a command of the core: $answer"
            answer["error"] in listOf("internal", "unknown_command") -> "${answer["message"]}"
            request.unread.isNotEmpty() -> "the agent did not look at ${request.unread}"
            else -> null
        } ?: continue
        failed++
        println("FAIL  $fields: $problem")
    }
    println("${examples.size - failed} of ${examples.size} examples are understood")
    if (failed > 0) exitProcess(1)
}
