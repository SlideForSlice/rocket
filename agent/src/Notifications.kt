package dev.rocket.agent

import android.app.ActivityOptions
import android.app.Notification
import android.app.UiAutomation
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Android connects this service while the core allows it. Only the notifications of the asked app are looked at. */
class Notifications : NotificationListenerService() {
    override fun onListenerConnected() { live = this }
    override fun onListenerDisconnected() { live = null }

    companion object {
        @Volatile private var live: Notifications? = null

        fun of(app: String, automation: UiAutomation): List<Note>? = live?.activeNotifications
            ?.filter { it.packageName == app && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
            ?.map { shown ->
                fun text(name: String) = shown.notification.extras.getCharSequence(name)?.toString() ?: ""
                Note(text(Notification.EXTRA_TITLE), text(Notification.EXTRA_BIG_TEXT).ifEmpty { text(Notification.EXTRA_TEXT) }) { open(shown, automation) }
            }

        /** Does what a tap on the notification does. Only the shell may bring an app to the front from the background. */
        private fun open(shown: StatusBarNotification, automation: UiAutomation): Boolean {
            val intent = shown.notification.contentIntent ?: return false
            val options = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= 34) options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            if (Build.VERSION.SDK_INT >= 29) automation.adoptShellPermissionIdentity()
            try {
                intent.send(null, 0, null, null, null, null, options.toBundle())
            } finally {
                if (Build.VERSION.SDK_INT >= 29) automation.dropShellPermissionIdentity()
            }
            if (shown.notification.flags and Notification.FLAG_AUTO_CANCEL != 0) live?.cancelNotification(shown.key)
            return true
        }
    }
}
