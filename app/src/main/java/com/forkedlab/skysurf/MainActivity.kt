package com.forkedlab.skysurf

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import org.json.JSONObject

@SuppressLint("SetTextI18n")
class MainActivity : Activity() {
    private lateinit var config: Config
    private lateinit var page: LinearLayout
    private val dp get() = resources.displayMetrics.density

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // The key field is on this screen, so keep it out of screenshots and recordings.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        config = Config(this)
        page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(22), px(28), px(22), px(40)) }
        setContentView(ScrollView(this).apply { setBackgroundColor(BG); fitsSystemWindows = true; addView(page) })
    }

    override fun onResume() { super.onResume(); build() }
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) = build()

    /** Checks the pasted key against Gemini and shows the auto-detected model. */
    private fun checkGeminiKey(k: String, brain: EditText) {
        val key = k.trim()
        if (key.isBlank()) { Toast.makeText(this, "Paste your Gemini API key first", Toast.LENGTH_LONG).show(); return }
        brain.setText("Checking Gemini key...")
        Thread {
            try {
                val model = Brain(config).validateKey(key)
                runOnUiThread {
                    brain.setText(model)
                    Toast.makeText(this, "Gemini key OK - model: " + model, Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    brain.setText("Auto (not verified)")
                    Toast.makeText(this, "Gemini key check failed: " + (e.message ?: "unknown error"), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun build() {
        page.removeAllViews()
        page.addView(text("Skysurf", 34, INK, true))
        page.addView(text("Talk to your phone. It looks at the screen and does the tapping for you.", 15, MUTED).apply { setPadding(0, px(4), 0, px(18)) })

        val key = field("Gemini API key", config.apiKey, true)
        val brain = field("Brain (auto-detected Gemini model)", if (config.model.isBlank()) "Auto" else config.model)
        brain.isFocusable = false
        // Auto-check as soon as a full key is pasted/typed, no extra tap needed.
        key.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                val k = s.toString().trim()
                if (k.length >= 30 && k != config.apiKey) {
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        if (key.text.toString().trim() == k) { config.apiKey = k; checkGeminiKey(k, brain) }
                    }, 900)
                }
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        val clock = toggle("Clock overlay", config.showClock) { config.showClock = it }
        val speak = toggle("Spoken replies", config.speak) { config.speak = it }
        val always = toggle("Keep listening with the screen off", config.always) { config.always = it }
        val oldWay = toggle("Compare: the old way (one action at a time)", config.oldWay) { config.oldWay = it }
        card("Your key", listOf(key, brain,
            text("Get a free Gemini key from Google AI Studio (aistudio.google.com/apikey), paste it above and Skysurf checks it and picks the best available Gemini model automatically. The key is stored encrypted on this phone and only sent to Google Gemini. If a model fails, Skysurf tries the next available one.", 13, MUTED),
            button("Save and check Gemini key") { config.apiKey = key.text.toString().trim(); checkGeminiKey(key.text.toString(), brain) }))
        card("Options", listOf(clock, speak, always, oldWay))

        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val a11y = AgentService.running
        val notes = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")?.contains(packageName) == true
        val cardRows = mutableListOf<View>()
        cardRows += step("Microphone", mic, "So it can hear you") { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1) }
        cardRows += step("Accessibility", a11y, "So it can see and tap the screen. Find Skysurf in the list and switch it on.") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        cardRows += step("Notifications", notes, "Optional. So it can read your messages and alarms when you ask.") {
            startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")) }
        card("Permissions", cardRows)

        card("How to use it", listOf(
            text("1.  Add the Skysurf tile to your quick settings, or point your phone's side button at Skysurf in Settings.", 15, INK),
            text("2.  Tap it and say what you want, like \"set an alarm for seven\" or \"message mum that I'm on my way\".", 15, INK),
            text("3.  Tap again while it's working to stop it. Press the volume keys to talk instead, or to stop.", 15, INK)))

        val last = runCatching { JSONObject(getSharedPreferences("skysurf", MODE_PRIVATE).getString("last", "") ?: "") }.getOrNull()
        if (last != null && last.length() > 0) {
            val rows = mutableListOf<View>()
            for (k in listOf("asked", "did", "actions", "seconds", "model", "in", "cached", "written", "out", "cost")) {
                if (!last.has(k)) continue
                val v = when (k) {
                    "seconds" -> "%.1f s".format(last.optDouble(k))
                    "cost" -> "%.2f cents".format(last.optDouble(k))
                    else -> last.optString(k)
                }
                rows += text(k.padEnd(9) + v, 13, MUTED)
            }
            rows += text("Cached input is the screen and instructions it already knew, so it costs a tenth. " +
                "The first step of a run pays to write that cache, which is why the first run of the day costs more.", 13, MUTED)
            card("Last run", rows)
        }
        page.addView(text("Skysurf can tap anything on your screen, including Send and Pay. Watch it, and tap the tile to stop it.", 13, MUTED).apply { setPadding(px(4), px(6), px(4), 0) })
    }

    private fun card(title: String, rows: List<View>) {
        page.addView(text(title.uppercase(), 12, MUTED, true).apply { setPadding(px(4), px(16), 0, px(6)); letterSpacing = 0.12f })
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(CARD); cornerRadius = px(18).toFloat() }
            setPadding(px(18), px(14), px(18), px(14))
        }
        rows.forEachIndexed { i, row ->
            if (i > 0) box.addView(View(this).apply { setBackgroundColor(LINE) }, LinearLayout.LayoutParams(-1, 1).apply { setMargins(0, px(12), 0, px(12)) })
            box.addView(row)
        }
        page.addView(box)
    }

    private fun step(title: String, done: Boolean, why: String, open: () -> Unit): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        words.addView(text((if (done) "Done  " else "") + title, 16, if (done) GREEN else INK, true))
        words.addView(text(why, 13, MUTED))
        row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        if (!done) row.addView(button("Open", open).apply { layoutParams = LinearLayout.LayoutParams(px(84), px(44)) })
        return row
    }

    private fun field(label: String, value: String, secret: Boolean = false): EditText {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(text(label, 13, MUTED, true))
        val input = EditText(this).apply {
            setText(value); hint = label
            textSize = 15f
            setTextColor(INK)
            setHintTextColor(MUTED)
            background = GradientDrawable().apply { setColor(BG); cornerRadius = px(12).toFloat(); setStroke(1, LINE) }
            setPadding(px(14), px(12), px(14), px(12))
            if (secret) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) }
        }
        box.addView(input)
        box.tag = input
        // The card holds the labelled box; callers want the input itself.
        return input
            
    }

    private class FieldHolder(val box: View, val input: EditText)

    private fun toggle(label: String, on: Boolean, change: (Boolean) -> Unit): View =
        Switch(this).apply {
            text = label; textSize = 15f; setTextColor(INK); isChecked = on
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            setOnCheckedChangeListener { _, v -> change(v) }
        }

    private fun button(label: String, tap: () -> Unit): Button = Button(this).apply {
        text = label; textSize = 15f; setTextColor(Color.WHITE); isAllCaps = false
        background = GradientDrawable().apply { setColor(INK); cornerRadius = px(12).toFloat() }
        layoutParams = LinearLayout.LayoutParams(-1, px(48))
        setOnClickListener { tap() }
    }

    private fun text(s: String, size: Int, colour: Int, bold: Boolean = false): TextView = TextView(this).apply {
        text = s; textSize = size.toFloat(); setTextColor(colour)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(0f, 1.25f)
    }

    private fun px(v: Int) = (v * dp).toInt()

    companion object {
        private val BG = Color.rgb(247, 246, 243)
        private val CARD = Color.WHITE
        private val INK = Color.rgb(28, 27, 26)
        private val MUTED = Color.rgb(112, 108, 102)
        private val LINE = Color.rgb(232, 230, 225)
        private val GREEN = Color.rgb(31, 122, 63)
    }
}
