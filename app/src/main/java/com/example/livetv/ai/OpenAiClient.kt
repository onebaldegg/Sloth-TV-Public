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

/**
 * OpenAI's Chat Completions API. Ollama speaks the same protocol on its /v1 address, so the same client serves both
 * (for Ollama there is no key, and the server is on your own network).
 */
class OpenAiClient(
    private val baseUrl: String,
    private val apiKey: String,
    override var model: String,
    private val ollama: Boolean
) : AiProvider {

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(if (ollama) 180 else 90, TimeUnit.SECONDS)   // a local model on modest hardware can be slow
        .build()

    private suspend fun call(path: String, body: JSONObject?): JSONObject = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(baseUrl + path)
        if (apiKey.isNotBlank()) b.header("Authorization", "Bearer $apiKey")
        if (body != null) b.post(body.toString().toRequestBody("application/json".toMediaType()))
        try {
            http.newCall(b.build()).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (!r.isSuccessful) {
                    AiUsage.refused(model, r.code, "")
                    throw GeminiClient.ApiError(friendly(r.code, text))
                }
                JSONObject(text).also { json ->
                    json.optJSONObject("usage")?.let { AiUsage.request(model, it.optLong("prompt_tokens"), it.optLong("completion_tokens")) }
                }
            }
        } catch (e: IOException) {
            throw GeminiClient.ApiError(
                if (ollama) "Could not reach Ollama at ${baseUrl.removeSuffix("/v1")}. Check the address and that the server is running and reachable from the TV."
                else "Could not reach OpenAI: ${e.message}")
        }
    }

    private fun friendly(code: Int, text: String): String {
        val msg = runCatching { JSONObject(text).getJSONObject("error").optString("message") }.getOrDefault("")
        return when {
            code == 401 -> "The API key was rejected. Check it in Settings > AI assistant."
            code == 429 -> "Usage limit or quota reached" + (if (msg.isNotBlank()) ": " + msg.take(120) else ".")
            code == 404 -> if (ollama) "That model is not installed on your Ollama server. Choose another in Settings > AI assistant > Model."
                else "That model is not available for this account. Choose another in Settings > AI assistant > Model."
            msg.isNotBlank() -> msg.take(220)
            else -> "Request failed (HTTP $code)"
        }
    }

    override suspend fun listModels(): List<String> {
        val arr = call("/models", null).optJSONArray("data") ?: return emptyList()
        val all = (0 until arr.length()).map { arr.getJSONObject(it) }
        if (ollama) return all.map { it.getString("id") }.sorted()
        val skip = Regex("embedding|whisper|tts|dall|image|audio|realtime|transcribe|moderation|search|codex|instruct|davinci|babbage|computer|vision")
        val chat = all.filter { m -> m.getString("id").let { id -> (id.startsWith("gpt-") || id.startsWith("chatgpt") || Regex("^o\\d").containsMatchIn(id)) && !skip.containsMatchIn(id) } }
        // Prefer the newest small GPT model (fast and inexpensive), then other GPT models, then reasoning models.
        return chat.sortedWith(compareBy<JSONObject>(
            { val id = it.getString("id"); if (id.startsWith("gpt-") && id.contains("mini")) 0 else if (id.startsWith("gpt-")) 1 else 2 }
        ).thenByDescending { it.optLong("created", 0) }).map { it.getString("id") }
    }

    override suspend fun ping(): String {
        val body = JSONObject().put("model", model).put("messages", JSONArray()
            .put(JSONObject().put("role", "user").put("content", "Reply with the single word OK")))
        val r = call("/chat/completions", body)
        return r.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty().trim()
    }

    override fun userTurn(text: String): JSONObject = JSONObject().put("role", "user").put("content", text)

    override suspend fun answer(history: MutableList<JSONObject>, system: String): KnowledgeAnswer {
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        history.forEach { messages.put(it) }
        val msg = call("/chat/completions", JSONObject().put("model", model).put("messages", messages))
            .optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?: throw GeminiClient.ApiError("The assistant returned nothing")
        history += msg
        val text = msg.optString("content").takeIf { it.isNotBlank() && it != "null" }
        return KnowledgeAnswer(text ?: "I could not find an answer for that.", searched = false)
    }

    override suspend fun chat(
        history: MutableList<JSONObject>, system: String, runTool: suspend (String, JSONObject) -> JSONObject
    ): String {
        repeat(6) {
            val messages = JSONArray().put(JSONObject().put("role", "system").put("content", system))
            history.forEach { messages.put(it) }
            val body = JSONObject().put("model", model).put("messages", messages).put("tools", AiTools.openAi())
            val msg = call("/chat/completions", body).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                ?: throw GeminiClient.ApiError("The assistant returned nothing")
            history += msg
            val calls = msg.optJSONArray("tool_calls")
            if (calls == null || calls.length() == 0) {
                return msg.optString("content").takeIf { it.isNotBlank() && it != "null" } ?: "I could not find an answer for that."
            }
            for (i in 0 until calls.length()) {
                val c = calls.getJSONObject(i)
                val fn = c.getJSONObject("function")
                val name = fn.getString("name")
                val args = when (val a = fn.opt("arguments")) {
                    is JSONObject -> a
                    is String -> runCatching { JSONObject(a.ifBlank { "{}" }) }.getOrDefault(JSONObject())
                    else -> JSONObject()
                }
                val result = try { runTool(name, args) } catch (e: Exception) { JSONObject().put("error", e.message ?: "failed") }
                history += JSONObject().put("role", "tool").put("tool_call_id", c.optString("id", "call_$i")).put("content", result.toString())
            }
        }
        return "I could not finish that search. Try asking in a simpler way."
    }
}
