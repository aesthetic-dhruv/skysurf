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
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        config = Config(this)
        page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(22), px(28), px(22), px(140)) }
        setContentView(ScrollView(this).apply { setBackgroundColor(BG); fitsSystemWindows = true; addView(page) })
    }

    override fun onResume() { super.onResume(); build() }
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) = build()

    private fun checkGeminiKey(k: String, status: TextView) {
        val key = k.trim()
        if (key.isBlank()) { Toast.makeText(this, "Paste your Gemini API key first", Toast.LENGTH_LONG).show(); return }
        status.text = "Checking Gemini key..."
        Thread {
            try {
                val model = Brain(config).validateKey(key)
                runOnUiThread { status.text = "Gemini key OK - model: " + model; Toast.makeText(this, "Gemini key OK - model: " + model, Toast.LENGTH_LONG).show() }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Gemini key check failed: " + (e.message ?: "unknown error"); Toast.makeText(this, "Gemini key check failed: " + (e.message ?: "unknown error"), Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun build() {
        page.removeAllViews()
        add(label("Skysurf", 34f, Color.WHITE, true))
        add(label("Talk to your phone and it does the tapping.", 16f, GREY))
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val service = AgentService.me != null
        head("Setup")
        row("Microphone", if (mic) "Ready" else "Allow", mic) { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1) }
        row("Screen control", if (service) "Ready" else "Turn on", service) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        val inbox = Inbox.me != null
        row("Read notifications", if (inbox) "Ready" else "Turn on", inbox) { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        add(label("For \"who is it from\", \"read the message\" and \"reply\". The phone reads messages out by itself.", 14f, GREY))
        row("Gemini API key", if (config.hasKey) "Saved" else "Missing", config.hasKey) {}
        add(label("Get a free Gemini key from Google AI Studio (aistudio.google.com/apikey) and paste it below. Skysurf checks it automatically and picks the best available Gemini model for your key - no model name to type. If a model fails, it tries the next available one.", 14f, GREY))
        val key = field(if (config.hasKey) "Paste a new Gemini key to replace it" else "Paste your Gemini API key", true)
        add(key)
        val keyStatus = label(if (config.model.isBlank()) "Model: auto-detect" else "Model: " + config.model, 14f, GREY)
        add(keyStatus)
        key.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                val k = s.toString().trim()
                if (k.length >= 30) android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ if (key.text.toString().trim() == k) { config.apiKey = k; checkGeminiKey(k, keyStatus) } }, 900)
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        add(button("Save and check Gemini key") { if (key.text.isNotBlank()) { config.apiKey = key.text.toString().trim(); checkGeminiKey(key.text.toString(), keyStatus) } })
        head("Try a command")
        val cmd = field("Open Chrome and find a pizza dough recipe", false)
        add(cmd)
        add(button("Run") {
            val s = AgentService.me
            if (s == null) Toast.makeText(this, "Turn on screen control first", Toast.LENGTH_SHORT).show()
            else if (cmd.text.isNotBlank()) { val t = cmd.text.toString(); moveTaskToBack(true); page.postDelayed({ s.typed(t) }, 500) }
        })
        head("From the lock screen")
        add(label("Add the Skysurf button to your quick settings. Tapping it wakes the phone, skips the swipe and starts listening.", 14f, GREY))
        toggle("Listen while the screen is off, for \"unlock the phone\" (uses more battery)", config.always) { config.always = it }
        head("Memory")
        val memory = AgentService.me?.memory
        if (memory == null || memory.all.isEmpty()) add(label("Nothing yet. Say \"remember this\" after something worked, or \"remember: my bank is the blue app\".", 14f, GREY))
        else { add(label("Tap a note to read or delete it.", 14f, GREY)); memory.all.reversed().forEach { n -> row(if (n.taught) n.steps else n.words, if (n.taught) "told" else "learned", false) {
            android.app.AlertDialog.Builder(this).setMessage(if (n.taught) n.steps else n.words + "\n\n" + n.steps.replace(" ;; ", "\n")).setPositiveButton("Delete") { _, _ -> memory.drop(n); build() }.setNegativeButton("Keep", null).show() } } }
        head("Games")
        add(label("Teach it left, right, up, down and stop in your voice, then say \"game mode\". The sound stays on this phone.", 14f, GREY))
        add(button("Learn my voice") { val s = AgentService.me; if (s != null) { moveTaskToBack(true); page.postDelayed(s::teach, 500) } })
        head("How it works")
        add(label("Brain: Gemini, model auto-detected" + if (config.model.isBlank()) "" else " (" + config.model + ")", 14f, GREY))
        toggle("Talk back", config.speak) { config.speak = it }
        toggle("Show the stopwatch", config.showClock) { config.showClock = it }
        toggle("Old way: one screenshot, one action", config.oldWay) { config.oldWay = it }
        head("Last runs")
        val runs = Stopwatch(this).last(5).lines().mapNotNull { l ->
            runCatching { JSONObject(l) }.getOrNull()?.run { "${optString("words")}\nfirst action ${optLong("firstAction", -1)} ms, done ${optLong("done")} ms, ${optString("result")}" }
        }
        add(label(runs.joinToString("\n\n").ifEmpty { "Nothing yet" }, 14f, GREY))
    }

    private fun px(v: Int) = (v * dp).toInt()
    private fun add(v: View) = page.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
    private fun head(t: String) = page.addView(label(t, 18f, Overlay.CYAN, true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(28) })
    private fun label(t: String, size: Float, c: Int, bold: Boolean = false) = TextView(this).apply { text = t; textSize = size; setTextColor(c); if (bold) typeface = Typeface.DEFAULT_BOLD }
    private fun box(c: Int) = GradientDrawable().apply { cornerRadius = 14 * dp; setColor(c) }
    private fun field(hintText: String, secret: Boolean) = EditText(this).apply {
        hint = hintText; setHintTextColor(0xFF64748B.toInt()); setTextColor(Color.WHITE)
        background = box(CARD); setPadding(px(14), px(14), px(14), px(14))
        inputType = InputType.TYPE_CLASS_TEXT or if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        if (secret) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }
    private fun button(t: String, go: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; textSize = 16f; setTextColor(BG); background = box(Overlay.CYAN); setOnClickListener { go() } }
    private fun row(t: String, state: String, ok: Boolean, go: () -> Unit) = add(LinearLayout(this).apply {
        background = box(CARD); setPadding(px(14), px(14), px(14), px(14))
        addView(label(t, 16f, Color.WHITE), LinearLayout.LayoutParams(0, -2, 1f))
        addView(label(state, 16f, if (ok) Overlay.LIME else 0xFFFACC15.toInt(), true), ViewGroup.LayoutParams(-2, -2))
        if (!ok) setOnClickListener { go() }
    })
    private fun toggle(t: String, v: Boolean, set: (Boolean) -> Unit) = add(Switch(this).apply { text = t; textSize = 16f; setTextColor(Color.WHITE); isChecked = v; minHeight = px(48); setOnCheckedChangeListener { _, c -> set(c) } })
    private companion object { const val BG = 0xFF0B0F14.toInt(); const val CARD = 0xFF151C25.toInt(); const val GREY = 0xFF94A3B8.toInt() }
}
