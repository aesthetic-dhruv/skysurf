package com.forkedlab.skysurf

import com.forkedlab.skysurf.core.LineBuffer
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class BrainError(message: String) : Exception(message)

/**
 * Talks to Google Gemini (generativelanguage.googleapis.com) with streaming. The action-line
 * protocol above this layer is unchanged: text is handed to onLine as soon as a line completes.
 * The model is auto-detected from the models list for the user's own API key; if a model
 * fails before producing anything, the next available model is tried.
 */
class Brain(private val config: Config) {
    @Volatile private var live: HttpURLConnection? = null
    @Volatile var cancelled = false; private set

    class Reply(val text: String, val stop: String, val cached: Long, val input: Long, val output: Long, val written: Long)

    fun begin() { cancelled = false }

    fun cancel() {
        cancelled = true
        val c = live
        Thread { runCatching { c?.disconnect() } }.start()
    }

    fun warmUp() = Thread {
        runCatching {
            (URL("https://generativelanguage.googleapis.com/").openConnection() as HttpURLConnection).run {
                requestMethod = "HEAD"; connectTimeout = 3000; readTimeout = 3000
                responseCode
                (errorStream ?: inputStream)?.use { it.readBytes() }
            }
        }
    }.apply { isDaemon = true; start() }

    /** Checks the key against Gemini and returns the auto-detected model that answered. */
    fun validateKey(key: String): String {
        val k = key.trim()
        if (k.isBlank()) throw BrainError("Paste your Gemini API key first.")
        val models = fetchModels(k, fresh = true)
        if (models.isEmpty()) throw BrainError("This Gemini key has no usable Gemini model.")
        var last: Exception? = null
        for (model in models.take(6)) {
            try {
                val body = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", "Reply with exactly: OK")))))
                    .put("generationConfig", JSONObject().put("maxOutputTokens", 64).put("temperature", 0))
                postJson("https://generativelanguage.googleapis.com/v1beta/models/" + enc(model) + ":generateContent", k, body)
                config.model = model
                return model
            } catch (e: BrainError) {
                if (isAuthError(e)) throw e
                last = e
            }
        }
        throw last ?: BrainError("Gemini key check failed.")
    }

    fun ask(system: String, messages: JSONArray, maxTokens: Int = 4096, onLine: (String) -> Unit): Reply {
        val key = config.apiKey.trim()
        if (key.isBlank()) throw BrainError("Add your Gemini API key in Skysurf setup.")
        val models = candidates(key)
        var last: Exception? = null
        for (model in models) {
            if (cancelled) throw BrainError("cancelled")
            var emitted = 0
            try {
                val reply = streamAsk(model, key, system, messages, maxTokens) { line -> emitted++; onLine(line) }
                if (reply.text.isBlank() && emitted == 0 && model != models.last()) continue
                config.model = model
                return reply
            } catch (e: Exception) {
                if (cancelled) throw BrainError("cancelled")
                if (e is BrainError && isAuthError(e)) throw e
                last = e
                // Only fall through to another model if nothing was acted on yet.
                if (emitted > 0) throw e
            }
        }
        throw last ?: BrainError("No Gemini model answered.")
    }

    private fun candidates(key: String): List<String> {
        val detected = try { fetchModels(key, fresh = false) } catch (e: BrainError) {
            if (isAuthError(e)) throw e else Config.MODELS
        } catch (e: Exception) { Config.MODELS }
        val list = if (detected.isEmpty()) Config.MODELS else detected
        val preferred = config.model.trim()
        return if (preferred.isNotEmpty() && list.contains(preferred))
            listOf(preferred) + list.filter { it != preferred } else list
    }

    private fun fetchModels(key: String, fresh: Boolean): List<String> {
        val stamp = key.hashCode()
        if (!fresh && cachedFor == stamp && System.currentTimeMillis() - cachedAt < 10 * 60 * 1000 && cachedModels.isNotEmpty())
            return cachedModels
        val names = mutableListOf<String>()
        var pageToken = ""
        do {
            var url = "https://generativelanguage.googleapis.com/v1beta/models?pageSize=100"
            if (pageToken.isNotEmpty()) url += "&pageToken=" + enc(pageToken)
            val json = getJson(url, key)
            val arr = json.optJSONArray("models") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val methods = m.optJSONArray("supportedGenerationMethods")
                var canGenerate = methods == null
                if (methods != null) for (j in 0 until methods.length())
                    if (methods.optString(j) == "generateContent") canGenerate = true
                if (!canGenerate) continue
                val name = m.optString("name").removePrefix("models/")
                if (isUsableGemini(name)) names.add(name)
            }
            pageToken = json.optString("nextPageToken")
        } while (pageToken.isNotEmpty())
        val ranked = names.distinct().sortedWith(compareByDescending<String> { score(it) }.thenByDescending { it })
        if (ranked.isNotEmpty()) { cachedModels = ranked; cachedFor = stamp; cachedAt = System.currentTimeMillis() }
        return ranked
    }

    private fun isUsableGemini(name: String): Boolean {
        val n = name.lowercase()
        if (!n.startsWith("gemini")) return false
        val bad = listOf("embedding", "aqa", "imagen", "veo", "tts", "image", "live", "audio", "robotics", "computer-use")
        return bad.none { n.contains(it) }
    }

    private fun score(name: String): Int {
        val n = name.lowercase()
        var s = 0
        val v = Regex("gemini-(\\d+)\\.(\\d+)").find(n)
        if (v != null) s += v.groupValues[1].toInt() * 1000 + v.groupValues[2].toInt() * 100
        if (n.contains("flash") && !n.contains("lite")) s += 80
        else if (n.contains("flash-lite")) s += 70
        else if (n.contains("pro")) s += 50
        if (n.contains("preview") || n.contains("exp")) s -= 40
        if (n.contains("thinking")) s -= 10
        return s
    }

    private fun streamAsk(model: String, key: String, system: String, messages: JSONArray, maxTokens: Int, onLine: (String) -> Unit): Reply {
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", convert(messages))
            .put("generationConfig", JSONObject().put("maxOutputTokens", maxTokens).put("temperature", 0.2))
        val conn = open("https://generativelanguage.googleapis.com/v1beta/models/" + enc(model) + ":streamGenerateContent?alt=sse", key)
        live = conn
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) throw BrainError(errorText(code, readAll(conn)))
            val lines = LineBuffer()
            val full = StringBuilder()
            var stop = "end_turn"; var input = 0L; var output = 0L; var cached = 0L
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    if (cancelled) throw BrainError("cancelled")
                    val raw = reader.readLine() ?: break
                    val data = raw.trim().removePrefix("data:").trim()
                    if (data.isEmpty() || data == "[DONE]") continue
                    val json = try { JSONObject(data) } catch (e: Exception) { continue }
                    json.optJSONObject("error")?.let { throw BrainError("Gemini: " + it.optString("message", "request failed")) }
                    val usage = json.optJSONObject("usageMetadata")
                    if (usage != null) {
                        input = usage.optLong("promptTokenCount", input)
                        output = usage.optLong("candidatesTokenCount", output)
                        cached = usage.optLong("cachedContentTokenCount", cached)
                    }
                    val cand = json.optJSONArray("candidates")?.optJSONObject(0) ?: continue
                    val finish = cand.optString("finishReason")
                    if (finish.isNotEmpty()) stop = if (finish == "MAX_TOKENS") "max_tokens" else "end_turn"
                    val parts = cand.optJSONObject("content")?.optJSONArray("parts") ?: continue
                    for (i in 0 until parts.length()) {
                        val part = parts.optJSONObject(i) ?: continue
                        if (part.optBoolean("thought", false)) continue
                        val text = part.optString("text")
                        if (text.isEmpty()) continue
                        full.append(text)
                        for (line in lines.feed(text)) onLine(line)
                    }
                }
            }
            lines.flush()?.let { onLine(it) }
            return Reply(full.toString(), stop, cached, input, output, 0)
        } finally {
            if (live === conn) live = null
            runCatching { conn.disconnect() }
        }
    }

    /** Converts the app's existing message blocks (text / base64 image) to Gemini contents. */
    private fun convert(messages: JSONArray): JSONArray {
        val out = JSONArray()
        for (i in 0 until messages.length()) {
            val msg = messages.optJSONObject(i) ?: continue
            val role = if (msg.optString("role") == "assistant") "model" else "user"
            val parts = JSONArray()
            when (val content = msg.opt("content")) {
                is String -> if (content.isNotEmpty()) parts.put(JSONObject().put("text", content))
                is JSONArray -> for (j in 0 until content.length()) {
                    val block = content.optJSONObject(j) ?: continue
                    when (block.optString("type")) {
                        "text" -> block.optString("text").let { if (it.isNotEmpty()) parts.put(JSONObject().put("text", it)) }
                        "image" -> {
                            val src = block.optJSONObject("source")
                            val data = src?.optString("data") ?: ""
                            if (data.isNotEmpty()) parts.put(JSONObject().put("inlineData", JSONObject()
                                .put("mimeType", src?.optString("media_type", "image/jpeg") ?: "image/jpeg")
                                .put("data", data)))
                        }
                    }
                }
            }
            if (parts.length() == 0) parts.put(JSONObject().put("text", " "))
            val last = if (out.length() > 0) out.optJSONObject(out.length() - 1) else null
            if (last != null && last.optString("role") == role) {
                val lastParts = last.optJSONArray("parts")
                for (j in 0 until parts.length()) lastParts.put(parts.opt(j))
            } else {
                out.put(JSONObject().put("role", role).put("parts", parts))
            }
        }
        if (out.length() == 0 || out.optJSONObject(0).optString("role") != "user") {
            val first = JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", "(continued)")))
            val fixed = JSONArray().put(first)
            for (i in 0 until out.length()) fixed.put(out.opt(i))
            return fixed
        }
        return out
    }

    private fun getJson(url: String, key: String): JSONObject {
        val conn = open(url, key)
        try {
            val code = conn.responseCode
            val text = readAll(conn)
            if (code !in 200..299) throw BrainError(errorText(code, text))
            return JSONObject(text)
        } finally { runCatching { conn.disconnect() } }
    }

    private fun postJson(url: String, key: String, body: JSONObject): JSONObject {
        val conn = open(url, key)
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = readAll(conn)
            if (code !in 200..299) throw BrainError(errorText(code, text))
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally { runCatching { conn.disconnect() } }
    }

    private fun open(url: String, key: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 120000
            setRequestProperty("x-goog-api-key", key)
            setRequestProperty("Content-Type", "application/json")
        }

    private fun readAll(conn: HttpURLConnection): String =
        try { (conn.errorStream ?: conn.inputStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "" }
        catch (e: Exception) { "" }

    private fun errorText(code: Int, body: String): String {
        val msg = try { JSONObject(body).optJSONObject("error")?.optString("message") ?: "" } catch (e: Exception) { "" }
        val status = try { JSONObject(body).optJSONObject("error")?.optString("status") ?: "" } catch (e: Exception) { "" }
        if (code == 400 && (msg.contains("API key", true) || status.contains("API_KEY")) || code == 401 || code == 403)
            return "Gemini API key is invalid or not allowed. Paste a key from Google AI Studio (aistudio.google.com/apikey). (HTTP " + code + ")"
        return "Gemini HTTP " + code + if (msg.isNotEmpty()) ": " + msg else ""
    }

    private fun isAuthError(e: BrainError): Boolean =
        e.message?.contains("API key is invalid") == true

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    companion object {
        @Volatile private var cachedModels: List<String> = emptyList()
        @Volatile private var cachedFor: Int = 0
        @Volatile private var cachedAt: Long = 0
    }
}
