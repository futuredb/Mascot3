package com.generativemascot.app.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

internal object CreationGreetingGenerator {
    private val client = OkHttpClient.Builder()
        .useProviderRelay()
        .dns(ProviderDnsFallback { it == "openrouter.ai" })
        .callTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    suspend fun generate(apiKey: String, prompt: String, profanity: Int, manner: Int): String? {
        val first = requestCopy(apiKey, prompt, manner) ?: return null
        if (profanity != 0 || !CreationCopyRules.containsRoughWords(first)) return first

        val retryPrompt = "$prompt\n\nПредыдущий вариант содержал грубое слово: ${JSONObject.quote(first)}. " +
            "Напиши новую реплику совсем без ругани и её заменителей."
        return requestCopy(apiKey, retryPrompt, manner)?.takeUnless(CreationCopyRules::containsRoughWords)
    }

    private suspend fun requestCopy(apiKey: String, prompt: String, manner: Int): String? =
        suspendCancellableCoroutine { continuation ->
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", prompt))
            val body = JSONObject().put("model", "openai/gpt-4.1-mini")
                .put("temperature", 1.0).put("max_tokens", 160)
                .put("response_format", JSONObject().put("type", "json_object"))
                .put("messages", messages)
            val request = Request.Builder()
                .url("https://openrouter.ai/api/v1/chat/completions")
                .header("Authorization", "Bearer $apiKey")
                .header("X-Title", "Mascot Android Greeting")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val greeting = response.use {
                        if (!it.isSuccessful) return@use null
                        runCatching {
                            JSONObject(it.body?.string().orEmpty()).optJSONArray("choices")
                                ?.optJSONObject(0)?.optJSONObject("message")?.optString("content")
                                ?.let(::JSONObject)?.takeIf { answer -> answer.length() == 1 }
                                ?.opt("text")?.let { text -> text as? String }
                                ?.let { text -> CreationCopyRules.validateAndLimit(text, manner) }
                        }.getOrNull()
                    }
                    continuation.resume(greeting)
                }
            })
        }
}
