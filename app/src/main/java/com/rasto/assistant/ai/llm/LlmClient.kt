package com.rasto.assistant.ai.llm

import com.rasto.assistant.core.Net
import com.rasto.assistant.data.AiProviderType
import org.json.JSONArray
import org.json.JSONObject

/** Yapay zekâ sağlayıcı arayüzü. Yeni sağlayıcı eklemek için bu arayüzü uygulamak yeterli. */
interface LlmClient {
    val label: String
    /** Telefonda çalışan küçük model mi? (daha sıkı denetlenir) */
    val onDevice: Boolean get() = false
    /** messages: (role "user"|"assistant", metin) */
    suspend fun complete(system: String, messages: List<Pair<String, String>>, json: Boolean = false): String
}

class OpenAiCompatibleClient(
    override val label: String,
    private val baseUrl: String,
    private val model: String,
    private val apiKey: String,
) : LlmClient {
    override suspend fun complete(system: String, messages: List<Pair<String, String>>, json: Boolean): String {
        val arr = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        messages.forEach { (r, t) -> arr.put(JSONObject().put("role", if (r == "assistant") "assistant" else "user").put("content", t)) }
        val body = JSONObject().put("model", model).put("messages", arr).put("temperature", 0.2).put("max_tokens", 900)
        val headers = HashMap<String, String>()
        if (apiKey.isNotBlank()) headers["Authorization"] = "Bearer $apiKey"
        if (baseUrl.contains("openrouter")) { headers["HTTP-Referer"] = "https://github.com/cloudehesap1/Rasto.1097"; headers["X-Title"] = "RASTO" }
        val res = JSONObject(Net.postJson(baseUrl.trimEnd('/') + "/chat/completions", body.toString(), headers))
        return res.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content", "")
    }
}

class GeminiClient(private val baseUrl: String, private val model: String, private val apiKey: String) : LlmClient {
    override val label = "Gemini"
    override suspend fun complete(system: String, messages: List<Pair<String, String>>, json: Boolean): String {
        val contents = JSONArray()
        messages.forEach { (r, t) ->
            contents.put(JSONObject().put("role", if (r == "assistant") "model" else "user").put("parts", JSONArray().put(JSONObject().put("text", t))))
        }
        val gen = JSONObject().put("temperature", 0.2).put("maxOutputTokens", 900)
        if (json) gen.put("responseMimeType", "application/json")
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
            .put("generationConfig", gen)
        // Anahtar URL yerine başlıkta gönderilir (yeni AI Studio "auth key"leri de böyle çalışır)
        val url = baseUrl.trimEnd('/') + "/models/" + model + ":generateContent"
        val res = JSONObject(Net.postJson(url, body.toString(), mapOf("x-goog-api-key" to apiKey)))
        val parts = res.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        return (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }
    }
}

class AnthropicClient(private val baseUrl: String, private val model: String, private val apiKey: String) : LlmClient {
    override val label = "Claude"
    override suspend fun complete(system: String, messages: List<Pair<String, String>>, json: Boolean): String {
        val arr = JSONArray()
        // Anthropic ardışık aynı rolü kabul etmez: birleştir
        val merged = ArrayList<Pair<String, String>>()
        for ((r, t) in messages) {
            val role = if (r == "assistant") "assistant" else "user"
            if (merged.isNotEmpty() && merged.last().first == role) merged[merged.size - 1] = role to (merged.last().second + "\n" + t)
            else merged.add(role to t)
        }
        if (merged.firstOrNull()?.first == "assistant") merged.add(0, "user" to "(önceki konuşma)")
        merged.forEach { (r, t) -> arr.put(JSONObject().put("role", r).put("content", t)) }
        val body = JSONObject().put("model", model).put("max_tokens", 900).put("system", system).put("messages", arr).put("temperature", 0.2)
        val res = JSONObject(
            Net.postJson(
                baseUrl.trimEnd('/') + "/messages", body.toString(),
                mapOf("x-api-key" to apiKey, "anthropic-version" to "2023-06-01")
            )
        )
        val content = res.getJSONArray("content")
        return (0 until content.length()).joinToString("") { content.getJSONObject(it).optString("text") }
    }
}

object LlmFactory {
    fun create(type: AiProviderType, baseUrl: String, model: String, key: String?): LlmClient? {
        if (type == AiProviderType.NONE) return null
        if (key.isNullOrBlank() && type != AiProviderType.CUSTOM) return null
        if (baseUrl.isBlank() || model.isBlank()) return null
        return when (type) {
            AiProviderType.GEMINI -> GeminiClient(baseUrl, model, key!!)
            AiProviderType.ANTHROPIC -> AnthropicClient(baseUrl, model, key!!)
            else -> OpenAiCompatibleClient(type.label, baseUrl, model, key ?: "")
        }
    }
}
