package dev.rocket.demo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.WebView
import android.widget.Button
import android.widget.LinearLayout

/** Opens by a link: rocket-demo://web shows a web page, any other one a map that zooms. */
class LinkActivity : MainActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        show(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        show(intent)
    }

    private fun show(intent: Intent) {
        val page = page()
        val isWide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        page.addView(text("Link: ${intent.dataString}", 16f))
        val isDark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        page.addView(text(if (isDark) "Theme dark" else "Theme light", 16f))
        page.addView(text("Language ${resources.configuration.locales[0].toLanguageTag()}", 16f))
        page.addView(Button(this).apply {
            text = "Is there a network?"
            setOnClickListener {
                val network = getSystemService(ConnectivityManager::class.java).activeNetwork
                text = if (network == null) "Offline" else "Online"
            }
        })
        page.addView(text(if (isWide) "Screen wide" else "Screen tall", 16f))
        if (intent.data?.host == "notify") notify(intent.data?.lastPathSegment ?: "")
        if (intent.data?.host == "web") page.addView(web(), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)) else addMap(page)
        setContentView(page)
    }

    private fun notify(name: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("orders", "Orders", NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(Intent.ACTION_VIEW, Uri.parse("rocket-demo://order/$name")).setPackage(packageName)
        val tap = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify(name.hashCode(), Notification.Builder(this, "orders").setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Order $name").setContentText("Ready for pickup").setContentIntent(tap).setAutoCancel(true).build())
    }

    private fun addMap(page: LinearLayout) {
        val shown = text("Zoom not changed", 16f)
        var zoom = 1f
        val gestures = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoom *= detector.scaleFactor
                shown.text = if (zoom > 1) "Closer" else "Farther"
                return true
            }
        })
        page.addView(shown)
        page.addView(View(this).apply {
            contentDescription = "Map"
            setBackgroundColor(Color.LTGRAY)
            setOnTouchListener { _, event -> gestures.onTouchEvent(event) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    private fun web() = WebView(this).apply {
        settings.javaScriptEnabled = true
        loadDataWithBaseURL(null, PAGE, "text/html", "utf-8", null)
    }

    private companion object {
        val PAGE = """
            <!DOCTYPE html><html lang="en"><head><meta name="viewport" content="width=device-width"></head><body>
            <h1>Delivery</h1>
            <p><label for="city">City</label> <input id="city"></p>
            <p><input id="street" placeholder="Street"></p>
            <p><input id="house" aria-label="House"></p>
            <p><label>Code <input id="code" type="password"></label></p>
            <p><label><input id="fast" type="checkbox">Express</label></p>
            <p><button id="order" onclick="say('Going to ' + city.value + (fast.checked ? ' express' : ''))">Place order</button>
               <button disabled>Cancel</button>
               <a href="#" onclick="say('Rules opened'); return false">Rules</a></p>
            <p id="answer">Nothing yet</p>
            <ul>${(1..60).joinToString("") { "<li>Address $it</li>" }}</ul>
            <button onclick="say('End of the page'); window.scrollTo(0, 0)">To the top</button>
            <script>function say(text) { document.getElementById('answer').textContent = text }</script>
            </body></html>
        """.trimIndent()
    }
}
