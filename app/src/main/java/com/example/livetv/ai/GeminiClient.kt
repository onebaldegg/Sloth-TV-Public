package com.example.livetv.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Talks to Google's Gemini API (the free AI Studio keys work). Supports the assistant's "call a tool" loop. */
class GeminiClient(private val apiKey: String, override var model: String) : AiProvider {

    class ApiError(message: String, val code: Int = 0) : Exception(message)

    private companion object {
        var searchRefusedAt = 0L      // after a refusal, stop asking for a while
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()
    private val base = "https://generativelanguage.googleapis.com/v1beta"

    private suspend fun call(path: String, body: JSONObject?): JSONObject = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(base + path).header("x-goog-api-key", apiKey)
        if (body != null) b.post(body.toString().toRequestBody("application/json".toMediaType()))
        http.newCall(b.build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            val asked = path.substringAfter("/models/", "").substringBefore(":")
            if (!r.isSuccessful) {
                val search = body?.toString()?.contains("google_search") == true
                AiUsage.refused(asked, if (search) 0 else r.code, (if (search) "(web search) " else "") + limitDetail(text))
                throw ApiError(friendly(r.code, text), r.code)
            }
            JSONObject(text).also { json ->
                json.optJSONObject("usageMetadata")?.let { u ->
                    AiUsage.request(asked, u.optLong("promptTokenCount") + u.optLong("toolUsePromptTokenCount"),
                        u.optLong("candidatesTokenCount") + u.optLong("thoughtsTokenCount"))
                }
            }
        }
    }

    /** Which limit Google says was hit (for the log): the quota's name and size. */
    private fun limitDetail(text: String): String = runCatching {
        val error = JSONObject(text).getJSONObject("error")
        val details = error.optJSONArray("details")
        val quotas = (0 until (details?.length() ?: 0)).flatMap { i ->
            val v = details!!.getJSONObject(i).optJSONArray("violations")
            (0 until (v?.length() ?: 0)).map { j ->
                val q = v!!.getJSONObject(j)
                "quota=${q.optString("quotaId")} limit=${q.optString("quotaValue", "?")} metric=${q.optString("quotaMetric")}"
            }
        }
        if (quotas.isNotEmpty()) quotas.joinToString("; ")
        else error.optString("status") + ": " + error.optString("message").take(300)
    }.getOrDefault("")

    private fun friendly(code: Int, text: String): String {
        val msg = runCatching { JSONObject(text).getJSONObject("error").optString("message") }.getOrDefault("")
        return when {
            code == 429 -> "Gemini's free usage limit was reached. Wait a minute and try again."
            code == 404 -> "That model is not available. Choose another in Settings > AI assistant > Model."
            code == 401 || code == 403 || msg.contains("API key", ignoreCase = true) ->
                "Gemini rejected the API key. Check it in Settings > AI assistant."
            msg.isNotBlank() -> msg.take(200)
            else -> "Gemini request failed (HTTP $code)"
        }
    }

    override var note: String? = null
        private set
    private var triedFallback = false

    /**
     * One generateContent call that survives a busy model: retries twice, then switches (for this question only) to a
     * lighter Flash-Lite model, which is also faster.
     */
    private suspend fun generate(body: JSONObject): JSONObject {
        var attempt = 0
        while (true) {
            try { return call("/models/$model:generateContent", body) }
            catch (e: ApiError) {
                val overloaded = e.code == 503 || e.code == 500 || e.message.orEmpty().contains("high demand", ignoreCase = true)
                val limited = e.code == 429          // free allowance used up: that is per model, so another model may still work
                if (!overloaded && !limited) throw e
                attempt++
                if (overloaded && attempt <= 2) { delay(1500L * attempt); continue }
                if (!triedFallback) {
                    triedFallback = true
                    val all = runCatching { listModels() }.getOrDefault(emptyList())
                    val alt = all.firstOrNull { it != model && it.contains("lite") } ?: all.firstOrNull { it != model }
                    if (alt != null) {
                        note = "$model was unavailable, so I used $alt for this answer"
                        model = alt; attempt = 0; continue
                    }
                }
                throw if (limited) e else ApiError("Gemini is busy right now. Please try again in a moment.", 503)
            }
        }
    }

    /**
     * Gemini models "think" before answering, which can take many seconds. This asks for as little as the model allows.
     * 0 = low thinking level (newer models), 1 = no thinking budget (2.5 models), 2 = leave it to the model.
     */
    private var thinkingMode = -1

    private fun genConfig(): JSONObject {
        if (thinkingMode < 0) thinkingMode = when {
            model.contains("gemini-3") || model.contains("latest") -> 0
            model.contains("2.5") -> 1
            else -> 2
        }
        val g = JSONObject().put("temperature", 0.3)
        when (thinkingMode) {
            0 -> g.put("thinkingConfig", JSONObject().put("thinkingLevel", "low"))
            1 -> g.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
        }
        return g
    }

    /** Models that can chat, best guess first (newest "flash" model preferred: fast and free-tier friendly). */
    override suspend fun listModels(): List<String> {
        val arr = call("/models?pageSize=200", null).optJSONArray("models") ?: return emptyList()
        val skip = Regex("embedding|tts|imagen|aqa|image|audio|live|robotics|computer|veo|learnlm|gemma")
        val names = (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { m -> (0 until (m.optJSONArray("supportedGenerationMethods")?.length() ?: 0))
                .any { m.optJSONArray("supportedGenerationMethods")!!.getString(it) == "generateContent" } }
            .map { it.getString("name").removePrefix("models/") }
            .filter { it.startsWith("gemini") && !skip.containsMatchIn(it) }
        return names.sortedWith(compareBy<String>(
            { if (it == "gemini-flash-latest") 0 else 1 },
            { if (it.contains("flash") && !it.contains("lite") && !Regex("preview|exp|thinking").containsMatchIn(it)) 0 else 1 },
            { if (it.contains("flash")) 0 else 1 }
        ).thenByDescending { it })
    }

    /** Picks and returns a sensible model when none was chosen. */
    override suspend fun autoModel(): String = listModels().firstOrNull() ?: throw ApiError("No Gemini models are available for this key")

    override fun userTurn(text: String): JSONObject = JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text)))

    override suspend fun ping(): String {
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", "Reply with the single word OK")))))
        val r = call("/models/$model:generateContent", body)
        return r.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
            ?.optJSONArray("parts")?.optJSONObject(0)?.optString("text").orEmpty().trim()
    }

    override suspend fun answer(history: MutableList<JSONObject>, system: String): KnowledgeAnswer {
        fun body(search: Boolean) = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", JSONArray(history))
            .apply { if (search) put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject()))) }
        // Search allowances differ by model, so try the chosen one and then the standard Flash model before answering without it.
        var found: JSONObject? = null
        val trySearch = System.currentTimeMillis() - searchRefusedAt > 60 * 60_000L
        for (m in if (trySearch) listOf(model, "gemini-flash-latest").distinct() else emptyList()) {
            try { found = call("/models/$m:generateContent", body(search = true)); break }
            catch (e: ApiError) {
                if (e.code == 401 || e.code == 403) throw e
                android.util.Log.w("SlothAI", "web search not available (HTTP ${e.code}, $m)")
            }
        }
        if (trySearch && found == null) searchRefusedAt = System.currentTimeMillis()
        val resp = found ?: generate(body(search = false))
        val cand = resp.optJSONArray("candidates")?.optJSONObject(0)
        val content = cand?.optJSONObject("content") ?: throw ApiError("The assistant returned nothing")
        val parts = content.optJSONArray("parts") ?: JSONArray()
        val text = (0 until parts.length()).map { parts.getJSONObject(it) }
            .filter { !it.optBoolean("thought") }.joinToString("") { it.optString("text") }.trim()
        // Only the words are kept for follow-ups: another model may answer the next one.
        history += JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", text)))
        val meta = cand.optJSONObject("groundingMetadata")
        val searched = (meta?.optJSONArray("webSearchQueries")?.length() ?: 0) > 0 ||
            (meta?.optJSONArray("groundingChunks")?.length() ?: 0) > 0
        return KnowledgeAnswer(text.ifBlank { "I could not find an answer for that." }, searched)
    }

    /**
     * One user turn. [history] holds the whole conversation (Gemini's own JSON, kept verbatim). When the model asks
     * for a tool, [runTool] answers it and the loop continues until the model replies with text.
     */
    override suspend fun chat(
        history: MutableList<JSONObject>, system: String,
        runTool: suspend (String, JSONObject) -> JSONObject
    ): String {
        val tools = AiTools.gemini()
        repeat(6) {
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                .put("contents", JSONArray(history))
                .put("tools", tools)
                .put("generationConfig", genConfig())
            val resp = try { generate(body) }
            catch (e: ApiError) {
                // Some models reject a particular "thinking" setting: try the next style (none is last).
                if (thinkingMode < 2 && e.message.orEmpty().contains("think", ignoreCase = true)) { thinkingMode++; return@repeat }
                throw e
            }
            val cand = resp.optJSONArray("candidates")?.optJSONObject(0)
                ?: throw ApiError(resp.optJSONObject("promptFeedback")?.optString("blockReason")?.let { "Request blocked: $it" }
                    ?: "The assistant returned nothing")
            val content = cand.optJSONObject("content") ?: throw ApiError("The assistant returned nothing")
            history += content
            val parts = content.optJSONArray("parts") ?: JSONArray()
            val calls = (0 until parts.length()).map { parts.getJSONObject(it) }.filter { it.has("functionCall") }
            if (calls.isEmpty()) {
                return (0 until parts.length()).mapNotNull { parts.getJSONObject(it).optString("text").takeIf { t -> t.isNotBlank() } }
                    .joinToString("\n").ifBlank { "I could not find an answer for that." }
            }
            val answers = JSONArray()
            for (c in calls) {
                val fc = c.getJSONObject("functionCall")
                val name = fc.getString("name")
                val result = try { runTool(name, fc.optJSONObject("args") ?: JSONObject()) }
                catch (e: Exception) { JSONObject().put("error", e.message ?: "failed") }
                answers.put(JSONObject().put("functionResponse",
                    JSONObject().put("name", name).put("response", JSONObject().put("result", result))))
            }
            history += JSONObject().put("role", "user").put("parts", answers)
        }
        return "I could not finish that search. Try asking in a simpler way."
    }
}
