package dev.rocket.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.io.ByteArrayOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Reads the screen and touches it through Android's own UiAutomation service. */
@Suppress("DEPRECATION")
class AndroidScreen(private val automation: UiAutomation, private val context: Context) : Screen {
    private val batched = Build.VERSION.SDK_INT >= 33
    /** Ask the app for many elements at once instead of one call per element. */
    private val prefetch = if (batched) flag("FLAG_PREFETCH_DESCENDANTS_DEPTH_FIRST") or flag("FLAG_PREFETCH_UNINTERRUPTIBLE") else 0
    private var activeLayer = Int.MIN_VALUE
    private var pressedAt = 0L

    init {
        val info = automation.serviceInfo
        info.flags = info.flags or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
            AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        automation.serviceInfo = info
    }

    override fun read(): UiNode? {
        // Compose does not report its changes to us, so a remembered tree can be stale.
        dropCache()
        val window = automation.windows.firstOrNull { it.isActive && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        activeLayer = window?.layer ?: Int.MIN_VALUE
        val root = window?.let { if (batched) it.getRoot(prefetch) else it.root } ?: automation.rootInActiveWindow
        return root?.let { convert(wholeTree(it)) }
    }

    override fun refresh(node: UiNode): UiNode? {
        val live = node.handle as? AccessibilityNodeInfo ?: return null
        return if (live.refresh()) convert(Branch(live)) else null
    }

    override fun isUnderAnotherWindow(x: Int, y: Int): Boolean {
        if (activeLayer == Int.MIN_VALUE) return false
        val rect = Rect()
        return automation.windows.any {
            it.getBoundsInScreen(rect)
            it.layer > activeLayer && it.type != TYPE_ACCESSIBILITY_OVERLAY && rect.contains(x, y)
        }
    }

    override fun press(x: Int, y: Int): Boolean {
        pressedAt = SystemClock.uptimeMillis()
        return touch(MotionEvent.ACTION_DOWN, x, y)
    }

    override fun release(x: Int, y: Int) = touch(MotionEvent.ACTION_UP, x, y)

    override fun cancelPress(x: Int, y: Int) { touch(MotionEvent.ACTION_CANCEL, x, y) }

    private fun touch(action: Int, x: Int, y: Int) = touch(action, listOf(x.toFloat() to y.toFloat()))

    private fun touch(action: Int, fingers: List<Pair<Float, Float>>): Boolean {
        val properties = Array(fingers.size) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val places = Array(fingers.size) {
            MotionEvent.PointerCoords().apply { x = fingers[it].first; y = fingers[it].second; pressure = 1f; size = 1f }
        }
        val event = MotionEvent.obtain(pressedAt, SystemClock.uptimeMillis(), action, fingers.size, properties, places,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        return automation.injectInputEvent(event, true).also { event.recycle() }
    }

    override fun setText(node: UiNode, value: String): Boolean {
        val live = node.handle as? AccessibilityNodeInfo ?: return false
        if (!live.isFocused) live.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val arguments = Bundle()
        arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        return live.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    override fun preview(): ByteArray? {
        val picture = automation.takeScreenshot() ?: return null
        val half = Bitmap.createScaledBitmap(picture, picture.width / 2, picture.height / 2, true)
        val output = ByteArrayOutputStream()
        half.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_QUALITY, output)
        half.recycle()
        picture.recycle()
        return output.toByteArray()
    }

    override fun drag(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMs: Long, holdMs: Long): Sent {
        if (!pressFirst(fromX, fromY)) return Sent.REFUSED
        frames(durationMs) { part ->
            touch(MotionEvent.ACTION_MOVE, fromX + ((toX - fromX) * part).toInt(), fromY + ((toY - fromY) * part).toInt())
        }
        val rest = nowMs() + holdMs
        while (nowMs() < rest) {
            sleepMs(FRAME_MS)
            touch(MotionEvent.ACTION_MOVE, toX, toY)
        }
        return if (release(toX, toY)) Sent.DONE else Sent.UNKNOWN
    }

    /** The touch is held back while a window opens, and the window may drop it. Nothing has moved yet, so it is pressed again. */
    private fun pressFirst(x: Int, y: Int): Boolean {
        repeat(2) {
            if (press(x, y) && (it == 1 || SystemClock.uptimeMillis() - pressedAt < Commands.HELD_BACK_MS)) return true
            cancelPress(x, y)
        }
        return false
    }

    private fun frames(durationMs: Long, move: (Float) -> Unit) {
        val started = nowMs()
        val total = maxOf(durationMs, FRAME_MS)
        while (true) {
            val part = minOf(1f, (nowMs() - started).toFloat() / total)
            move(part)
            if (part == 1f) return
            sleepMs(FRAME_MS)
        }
    }

    override fun pinch(x: Int, y: Int, from: Pair<Int, Int>, to: Pair<Int, Int>, durationMs: Long): Sent {
        fun fingers(action: Int, part: Float): Boolean {
            val dx = from.first + (to.first - from.first) * part
            val dy = from.second + (to.second - from.second) * part
            return touch(action, listOf(x - dx to y - dy, x + dx to y + dy))
        }
        if (!pressFirst(x - from.first, y - from.second)) return Sent.REFUSED
        if (!fingers(SECOND_DOWN, 0f)) {
            cancelPress(x - from.first, y - from.second)
            return Sent.REFUSED
        }
        frames(durationMs) { fingers(MotionEvent.ACTION_MOVE, it) }
        val lifted = fingers(SECOND_UP, 1f)
        return if (release(x - to.first, y - to.second) && lifted) Sent.DONE else Sent.UNKNOWN
    }

    override fun typeKeys(text: String): Sent {
        val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray()) ?: return Sent.REFUSED
        val done = press(KeyEvent.KEYCODE_MOVE_END) == Sent.DONE && events.all { key(it.action, it.keyCode, it.metaState) }
        return if (done) Sent.DONE else Sent.UNKNOWN
    }

    override fun pressKey(key: String): Sent = when (key) {
        "back" -> system(AccessibilityService.GLOBAL_ACTION_BACK)
        "home" -> system(AccessibilityService.GLOBAL_ACTION_HOME)
        else -> press(KEYS[key] ?: throw IllegalArgumentException("Unknown key: $key"))
    }

    private fun system(action: Int) = if (automation.performGlobalAction(action)) Sent.DONE else Sent.REFUSED

    private fun press(code: Int): Sent = when {
        !key(KeyEvent.ACTION_DOWN, code, 0) -> Sent.REFUSED
        !key(KeyEvent.ACTION_UP, code, 0) -> Sent.UNKNOWN
        else -> Sent.DONE
    }

    private fun key(action: Int, code: Int, meta: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val event = KeyEvent(now, now, action, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        return automation.injectInputEvent(event, true)
    }

    override fun isKeyboardOpen() = automation.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

    override fun isFieldFocused() = automation.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isEditable == true

    override fun currentApp() = automation.rootInActiveWindow?.packageName?.toString() ?: ""

    /** Only the app on the screen may use the clipboard, so the agent borrows the rights of adb shell for it. */
    override fun getClipboard(): String = asShell {
        manager().primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString() ?: ""
    }

    override fun setClipboard(text: String) = asShell { manager().setPrimaryClip(ClipData.newPlainText("", text)) }

    private fun manager() = context.getSystemService(ClipboardManager::class.java)

    private fun <T> asShell(action: () -> T): T {
        if (Build.VERSION.SDK_INT < 29) return action()
        automation.adoptShellPermissionIdentity()
        try { return action() } finally { automation.dropShellPermissionIdentity() }
    }

    override fun picture(node: UiNode?): ByteArray? {
        val whole = automation.takeScreenshot() ?: return null
        val full = Bounds(0, 0, whole.width, whole.height)
        val area = node?.bounds?.within(full) ?: full
        if (area.isEmpty) return null
        val part = Bitmap.createBitmap(whole, area.left, area.top, area.right - area.left, area.bottom - area.top)
        val output = ByteArrayOutputStream()
        part.compress(Bitmap.CompressFormat.PNG, 100, output)
        return output.toByteArray()
    }

    override fun notifications(app: String) = Notifications.of(app, automation)

    private var watcher: TouchWatcher? = null

    override fun touches(watch: Boolean): List<Act> {
        if (watch) return (watcher ?: TouchWatcher(automation, context).also { watcher = it }).take()
        return watcher?.stop().orEmpty().also { watcher = null }
    }

    override fun nowMs() = SystemClock.uptimeMillis()
    override fun sleepMs(ms: Long) = SystemClock.sleep(ms)

    private fun dropCache() {
        if (Build.VERSION.SDK_INT >= 34) automation.clearCache() else automation.serviceInfo = automation.serviceInfo
    }

    private class Branch(val node: AccessibilityNodeInfo, var children: List<Branch> = emptyList())

    /**
     * An answer takes about 3 ms of waiting and almost no work, and the elements that Android promises to send ahead come
     * later than the next question. So the whole level of the tree is asked at once: it is 3 times faster.
     */
    private fun wholeTree(root: AccessibilityNodeInfo): Branch {
        val tree = Branch(root)
        var level = listOf(tree)
        repeat(MAX_DEPTH) {
            val questions = level.flatMap { parent -> List(parent.node.childCount) { index -> Callable { child(parent.node, index)?.let { Branch(it) } } } }
            if (questions.isEmpty()) return tree
            val answers = readers.invokeAll(questions).map { it.get() }.iterator()
            for (parent in level) parent.children = List(parent.node.childCount) { answers.next() }.filterNotNull()
            level = level.flatMap { it.children }
        }
        return tree
    }

    private fun convert(branch: Branch): UiNode {
        val node = branch.node
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val hint = node.hintText?.toString() ?: ""
        val editable = node.isEditable
        val text = if (node.isShowingHintText) "" else node.text?.toString() ?: ""
        // Since Android 16 a web page keeps the caption of a field or a checkbox here.
        val extra = if (Build.VERSION.SDK_INT >= 36 && node.childCount == 0) node.supplementalDescription?.toString() ?: "" else ""
        return UiNode(
            className = node.className?.toString() ?: "",
            text = text,
            description = node.contentDescription?.toString() ?: if (editable || text.isNotBlank()) "" else extra,
            hint = hint,
            label = if (editable) node.labeledBy?.text?.toString() ?: extra else "",
            resourceId = node.viewIdResourceName ?: "",
            bounds = Bounds(rect.left, rect.top, rect.right, rect.bottom),
            // A web page calls everything on it visible and marks what is scrolled away.
            visible = node.isVisibleToUser && !node.extras.getBoolean(WEB_OFFSCREEN),
            enabled = node.isEnabled,
            clickable = node.isClickable,
            editable = editable,
            password = node.isPassword,
            secret = node.isPassword || node.inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION) in PASSWORDS,
            checkable = node.isCheckable,
            checked = node.isChecked,
            invalid = node.isContentInvalid || node.error != null,
            scrollable = node.isScrollable,
            more = if (node.isScrollable) more(node) else null,
            pane = if (Build.VERSION.SDK_INT >= 28) node.paneTitle?.toString() ?: "" else "",
            children = branch.children.map { convert(it) },
            handle = node,
        )
    }

    /** Compose names the sides. Older lists offer only "forward" and "back", which do not tell down from right. */
    private fun more(node: AccessibilityNodeInfo): Set<Direction>? {
        val offered = node.actionList.mapNotNull { SIDES[it.id] }
        return if (offered.isEmpty()) null else offered.toSet()
    }

    private fun child(node: AccessibilityNodeInfo, index: Int): AccessibilityNodeInfo? = try {
        if (batched) node.getChild(index, prefetch) else node.getChild(index)
    } catch (gone: NullPointerException) {
        null // The window closed while it was being read.
    }

    private fun flag(name: String) = AccessibilityNodeInfo::class.java.getField(name).getInt(null)

    private companion object {
        const val MAX_DEPTH = 200
        const val READERS = 8
        val readers = Executors.newFixedThreadPool(READERS) { work -> Thread(work).apply { isDaemon = true } }
        const val SCREENSHOT_QUALITY = 70
        const val TYPE_ACCESSIBILITY_OVERLAY = 4
        const val WEB_OFFSCREEN = "AccessibilityNodeInfo.offscreen"
        const val FRAME_MS = 8L
        const val SECOND_DOWN = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        const val SECOND_UP = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        val PASSWORDS = setOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        )
        val SIDES = mapOf(
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id to Direction.UP,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id to Direction.DOWN,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id to Direction.LEFT,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id to Direction.RIGHT,
        )
        val KEYS = mapOf(
            "enter" to KeyEvent.KEYCODE_ENTER,
            "delete" to KeyEvent.KEYCODE_DEL,
            "tab" to KeyEvent.KEYCODE_TAB,
            "search" to KeyEvent.KEYCODE_SEARCH,
        )
    }
}
