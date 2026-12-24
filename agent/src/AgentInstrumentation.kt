package dev.rocket.agent

import android.app.Instrumentation
import android.app.KeyguardManager
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Build
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Entry point, started with `adb shell am instrument`. Serves one computer at a time:
 * one JSON request per line in, one JSON answer per line out.
 */
class AgentInstrumentation : Instrumentation() {
    private var token = ""
    private var name = ""

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        token = arguments?.getString("token") ?: ""
        name = arguments?.getString("socket") ?: ""
        start()
    }

    override fun onStart() {
        super.onStart()
        val result = Bundle()
        try {
            require(token.isNotEmpty() && name.isNotEmpty()) { "Start the agent with -e token <secret> -e socket <name>" }
            // Keep TalkBack and other accessibility services working next to the agent.
            val automation = getUiAutomation(DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            serve(AndroidScreen(automation, targetContext))
        } catch (error: Throwable) {
            result.putString("agent_error", error.toString())
        }
        finish(0, result)
    }

    private fun serve(screen: AndroidScreen) {
        val requests = Requests(screen)
        // Another app could take a known name first and answer instead of the agent, so the core gives a new one each time.
        val server = LocalServerSocket(name)
        while (true) {
            val socket = server.accept()
            try {
                if (!talk(socket, screen, requests)) return
            } catch (lost: java.io.IOException) {
                // The computer went away. Wait for the next one.
            } finally {
                socket.close()
            }
        }
    }

    /** Returns false when the computer asked the agent to stop. */
    private fun talk(socket: LocalSocket, screen: AndroidScreen, requests: Requests): Boolean {
        val input = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
        val output = socket.outputStream
        // Any app on the phone can reach this socket, so the first line must carry the secret.
        socket.soTimeout = TOKEN_TIMEOUT_MS
        if (input.readLine() != token) return true
        socket.soTimeout = 0
        val locked = targetContext.getSystemService(KeyguardManager::class.java).isDeviceLocked
        val greeting = JSONObject().put("ready", true).put("protocol", PROTOCOL).put("sdk", Build.VERSION.SDK_INT).put("locked", locked)
        output.write("$greeting\n".toByteArray())
        while (true) {
            val line = input.readLine() ?: return true
            val request = JSONObject(line)
            if (request.optString("command") == "stop") return false
            if (request.optString("command") == "screenshot") {
                val image = try { screen.preview() } catch (error: Throwable) { null }
                val answer = JSONObject().put("id", request.optLong("id")).put("ok", image != null).put("bytes", image?.size)
                output.write((answer.toString() + "\n").toByteArray())
                image?.let { output.write(it) }
                output.flush()
                continue
            }
            val answer = requests.answer(Request(plain(request) as Map<*, *>))
            output.write("${JSONObject(answer)}\n".toByteArray(Charsets.UTF_8))
            output.flush()
        }
    }

    private fun plain(value: Any?): Any? = when (value) {
        is JSONObject -> value.keys().asSequence().associateWith { plain(value.get(it)) }
        is JSONArray -> List(value.length()) { plain(value.get(it)) }
        JSONObject.NULL -> null
        else -> value
    }

    private companion object {
        const val TOKEN_TIMEOUT_MS = 2000
        const val DONT_SUPPRESS_ACCESSIBILITY_SERVICES = 1
    }
}
