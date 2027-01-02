package dev.droidc.portal.sample

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** One button, which starts the Linux side, and what that side said. */
class SampleActivity : Activity() {
    lateinit var button: Button
        private set
    lateinit var text: TextView
        private set
    private var guest: Guest? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        button = Button(this).apply { setText(R.string.open_a_file); setOnClickListener { open() } }
        text = TextView(this)
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(button)
            addView(text)
        })
    }

    private fun open() {
        guest?.stop()
        text.text = ""
        guest = Guest(this) { line -> runOnUiThread { text.append("$line\n") } }.apply { start() }
    }

    override fun onDestroy() {
        guest?.stop()
        super.onDestroy()
    }
}
