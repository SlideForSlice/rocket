package dev.rocket.demo

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** A tiny shop to test against: a sign-in screen and a screen with a long list. */
open class MainActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (Session(this).isSaved()) showShop() else showSignIn()
    }

    private fun showSignIn() {
        val page = page()
        page.addView(text("Happy Paws", 26f))
        val email = field("Email", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val password = field("Password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val message = text("", 16f)
        page.addView(email)
        page.addView(password)
        page.addView(button("Log in") {
            if (email.text.toString() == "anna@test.com" && password.text.toString() == "secret") {
                Session(this).save()
                showShop()
            } else message.text = "Wrong email or password"
        })
        page.addView(message)
        setContentView(page)
    }

    private fun showShop() {
        var count = 0
        val page = page()
        val cart = text("In the cart: 0", 18f)
        page.addView(text("Hello, Anna", 26f))
        page.addView(cart)
        val actions = LinearLayout(this)
        actions.addView(button("About the shop") { startActivity(Intent(this, AboutActivity::class.java)) }, column())
        actions.addView(button("Terms") {
            AlertDialog.Builder(this).setMessage("Free delivery").setPositiveButton("Got it", null).show()
        }, column())
        actions.addView(button("Favorites") {}, column())
        actions.addView(button("Add pet food") { cart.text = "In the cart: ${++count}" }, column())
        page.addView(actions)
        page.addView(field("Comment", InputType.TYPE_CLASS_TEXT))
        page.addView(Switch(this).apply { text = "Newsletter" })
        val sound = LinearLayout(this)
        sound.addView(text("Sound", 16f), column())
        sound.addView(Switch(this))
        page.addView(sound)
        val touch = text("Press me", 18f)
        touch.setOnTouchListener(object : View.OnTouchListener {
            private val gestures = GestureDetector(this@MainActivity, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(event: MotionEvent) = true
                override fun onDoubleTap(event: MotionEvent): Boolean { touch.text = "Double"; return true }
                override fun onLongPress(event: MotionEvent) { touch.text = "Long" }
            })
            override fun onTouch(view: View, event: MotionEvent) = gestures.onTouchEvent(event)
        })
        page.addView(touch)
        val list = page()
        for (i in 1..40) {
            val row = LinearLayout(this)
            row.addView(text("Item $i", 16f), column())
            row.addView(text("${i * 10} USD", 16f))
            list.addView(row)
        }
        val scroll = ScrollView(this)
        scroll.addView(list)
        page.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(page)
    }

    private fun column() = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)

    protected fun page() = LinearLayout(this).apply {
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        orientation = LinearLayout.VERTICAL
        val gap = (16 * resources.displayMetrics.density).toInt()
        setPadding(gap, gap, gap, gap)
    }

    protected fun text(value: String, size: Float) = TextView(this).apply { text = value; textSize = size }

    private fun field(name: String, type: Int) = EditText(this).apply {
        hint = name
        inputType = type
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    }

    protected fun button(name: String, action: (View) -> Unit) = Button(this).apply {
        text = name
        setAllCaps(false)
        setOnClickListener { action(it) }
    }
}

class AboutActivity : MainActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val page = page()
        page.addView(text("We have sold pet food since 1998", 26f))
        page.addView(button("Close") { finish() })
        setContentView(page)
    }
}
