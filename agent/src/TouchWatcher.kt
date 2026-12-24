package dev.rocket.agent

import android.app.UiAutomation
import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.view.Display
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/** Watches what a person does with the phone. Touches of the agent itself do not pass through the sensor, so they are not seen. */
class TouchWatcher(private val automation: UiAutomation, private val context: Context) {
    private val screen = AndroidScreen(automation, context)
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN") private val wakeUp = java.lang.Object()
    private var isTouched = false
    @Volatile private var seen: Seen? = null
    @Volatile private var isOn = true
    @Volatile private var problem: Throwable? = null
    private val recorder = Recorder({ seen }, ::over, screen::refresh)
    private val hasBackGesture = shell("settings get secure navigation_mode").trim() == "2"
    private val sensors: List<ParcelFileDescriptor>

    init {
        val screens = Fingers.screens(shell("getevent -lp"))
        if (screens.isEmpty()) throw CommandError("no_touchscreen", "The phone does not show its touchscreen to adb")
        sensors = screens.map { (path, width, height) ->
            automation.executeShellCommand("cat $path").also { follow { listen(it, width, height) } }
        }
        follow { look() }
    }

    fun take(): List<Act> {
        problem?.let { throw CommandError("touches_lost", "The touches are not watched any more: $it") }
        return recorder.take()
    }

    fun stop(): List<Act> {
        look(once = true)
        isOn = false
        sensors.forEach { it.close() }
        synchronized(wakeUp) { wakeUp.notify() }
        return recorder.finish()
    }

    private fun follow(work: () -> Unit) {
        thread(isDaemon = true) { try { work() } catch (error: Throwable) { if (isOn) problem = error } }
    }

    private fun look(once: Boolean = false) {
        while (isOn) {
            screen.read()?.let { seen = Seen(it, (it.handle as AccessibilityNodeInfo).packageName?.toString() ?: "", screen.isKeyboardOpen()) }
            recorder.look()
            if (once) return
            synchronized(wakeUp) {
                if (!isTouched) wakeUp.wait(LOOK_MS)
                isTouched = false
            }
            // After a touch the app needs a moment to answer.
            SystemClock.sleep(ANSWER_MS)
        }
    }

    private fun listen(sensor: ParcelFileDescriptor, width: Int, height: Int) {
        val input = DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(sensor))
        val timeSize = if (Process.is64Bit()) 16 else 8
        val event = ByteArray(timeSize + 8)
        val buffer = ByteBuffer.wrap(event).order(ByteOrder.nativeOrder())
        val fingers = Fingers()
        var wasDown = false
        try {
            while (true) {
                input.readFully(event)
                val now = fingers.event(buffer.getShort(timeSize).toInt(), buffer.getShort(timeSize + 2).toInt(), buffer.getInt(timeSize + 4)) ?: continue
                val at = if (timeSize == 16) buffer.getLong(0) * 1000 + buffer.getLong(8) / 1000 else buffer.getInt(0) * 1000L + buffer.getInt(4) / 1000
                if (now.isEmpty() && !wasDown) continue
                wasDown = now.isNotEmpty()
                val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
                @Suppress("DEPRECATION") val size = Point().also { display.getRealSize(it) }
                val places = now.map { (x, y) -> Fingers.onScreen(x.toDouble() / width, y.toDouble() / height, display.rotation, size.x, size.y) }
                val density = context.resources.displayMetrics.density
                recorder.move(places, at, Panel(size.x, size.y, density, ViewConfiguration.getLongPressTimeout().toLong(), hasBackGesture))
                if (!wasDown) synchronized(wakeUp) {
                    isTouched = true
                    wakeUp.notify()
                }
            }
        } catch (end: EOFException) {
            if (isOn) throw end
        } catch (closed: IOException) {
            if (isOn) throw closed
        }
    }

    private fun over(x: Int, y: Int): Over? {
        val rect = Rect()
        val windows = automation.windows
        val active = windows.firstOrNull { it.isActive && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD } ?: return null
        val top = windows.filter { it.layer > active.layer && it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .filter { it.getBoundsInScreen(rect); rect.contains(x, y) }.maxByOrNull { it.layer } ?: return null
        return Over(top.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD, top.root?.let { idAt(it, x, y, rect) } ?: "")
    }

    private fun idAt(node: AccessibilityNodeInfo, x: Int, y: Int, rect: Rect): String = try {
        node.getBoundsInScreen(rect)
        // What is drawn last lies on top.
        if (!rect.contains(x, y)) "" else (node.childCount - 1 downTo 0).asSequence()
            .mapNotNull { node.getChild(it) }.map { idAt(it, x, y, rect) }.firstOrNull { it.isNotEmpty() }
            ?: node.viewIdResourceName ?: ""
    } catch (gone: NullPointerException) {
        "" // The window closed while it was being read.
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes().toString(Charsets.UTF_8) }

    private companion object {
        const val LOOK_MS = 200L
        const val ANSWER_MS = 50L
    }
}
