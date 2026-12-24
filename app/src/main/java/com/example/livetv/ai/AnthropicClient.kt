package com.example.livetv.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Anthropic's Messages API (Claude). */
class AnthropicClient(private val apiKey: String, override var model: String) : AiProvider {

    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()
    private val base = "https://api.anthropic.com/v1"

    private suspend fun call(path: String, body: JSONObject?): JSONObject = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(base + path)
            .header("x-api-key", apiKey).header("anthropic-version", "2023-06-01")
        if (body != null) b.post(body.toString().toRequestBody("application/json".toMediaType()))
        try {
            http.newCall(b.build()).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (!r.isSuccessful) {
                    AiUsage.refused(model, r.code, "")
                    throw GeminiClient.ApiError(friendly(r.code, text))
                }
                JSONObject(text).also { json ->
                    json.optJSONObject("usage")?.let { AiUsage.request(model, it.optLong("input_tokens"), it.optLong("output_tokens")) }
                }
            }
        } catch (e: IOException) { throw GeminiClient.ApiError("Could not reach Anthropic: ${e.message}") }
    }

    private fun friendly(code: Int, text: String): String {
        val msg = runCatching { JSONObject(text).getJSONObject("error").optString("message") }.getOrDefault("")
        return when {
            code == 401 || code == 403 -> "The API key was rejected. Check it in Settings > AI assistant."
            code == 429 -> "Usage limit reached. Wait a moment and try again."
            code == 404 -> "That model is not available for this account. Choose another in Settings > AI assistant > Model."
            msg.isNotBlank() -> msg.take(220)
            else -> "Request failed (HTTP $code)"
        }
    }

    override suspend fun listModels(): List<String> {
        val arr = call("/models?limit=100", null).optJSONArray("data") ?: return emptyList()
        val all = (0 until arr.length()).map { arr.getJSONObject(it) }
        // Newest first. Prefer the small, fast Haiku models for this job, then Sonnet, then the rest.
        return all.sortedWith(compareBy<JSONObject>(
            { val id = it.getString("id"); if (id.contains("haiku")) 0 else if (id.contains("sonnet")) 1 else 2 }
        ).thenByDescending { it.optString("created_at") }).map { it.getString("id") }
    }

    override suspend fun ping(): String {
        val body = JSONObject().put("model", model).put("max_tokens", 20).put("messages", JSONArray()
            .put(JSONObject().put("role", "user").put("content", "Reply with the single word OK")))
        val r = call("/messages", body)
        return r.optJSONArray("content")?.optJSONObject(0)?.optString("text").orEmpty().trim()
    }

    override fun userTurn(text: String): JSONObject = JSONObject().put("role", "user").put("content", text)

    override suspend fun answer(history: MutableList<JSONObject>, system: String): KnowledgeAnswer {
        var search = true
        var searched = false
        val text = StringBuilder()
        repeat(4) {
            val body = JSONObject().put("model", model).put("max_tokens", 1500).put("system", system)
                .put("messages", JSONArray(history))
            if (search) body.put("tools", JSONArray().put(
                JSONObject().put("type", "web_search_20250305").put("name", "web_search").put("max_uses", 3)))
            val resp = try { call("/messages", body) }
            catch (e: GeminiClient.ApiError) {
                if (!search) throw e
                search = false
                return@repeat
            }
            val content = resp.optJSONArray("content") ?: JSONArray()
            history += JSONObject().put("role", "assistant").put("content", content)
            for (i in 0 until content.length()) {
                val block = content.getJSONObject(i)
                when (block.optString("type")) {
                    "text" -> text.append(block.optString("text"))
                    "web_search_tool_result" -> searched = true
                }
            }
            if (resp.optString("stop_reason") != "pause_turn")
                return KnowledgeAnswer(text.toString().trim().ifBlank { "I could not find an answer for that." }, searched)
        }
        return KnowledgeAnswer(text.toString().trim().ifBlank { "I could not finish that answer. Try again." }, searched)
    }

    override suspend fun chat(
        history: MutableList<JSONObject>, system: String, runTool: suspend (String, JSONObject) -> JSONObject
    ): String {
        repeat(6) {
            val body = JSONObject().put("model", model).put("max_tokens", 1024).put("system", system)
                .put("messages", JSONArray(history)).put("tools", AiTools.anthropic())
            val resp = call("/messages", body)
            val content = resp.optJSONArray("content") ?: JSONArray()
            history += JSONObject().put("role", "assistant").put("content", content)
            val blocks = (0 until content.length()).map { content.getJSONObject(it) }
            val uses = blocks.filter { it.optString("type") == "tool_use" }
            if (uses.isEmpty()) {
                return blocks.filter { it.optString("type") == "text" }.joinToString("\n") { it.optString("text") }
                    .ifBlank { "I could not find an answer for that." }
            }
            val results = JSONArray()
            for (u in uses) {
                val result = try { runTool(u.getString("name"), u.optJSONObject("input") ?: JSONObject()) }
                catch (e: Exception) { JSONObject().put("error", e.message ?: "failed") }
                results.put(JSONObject().put("type", "tool_result").put("tool_use_id", u.getString("id")).put("content", result.toString()))
            }
            history += JSONObject().put("role", "user").put("content", results)
        }
        return "I could not finish that search. Try asking in a simpler way."
    }
}
