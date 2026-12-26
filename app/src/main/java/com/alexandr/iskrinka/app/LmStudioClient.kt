
package com.alexandr.iskrinka.app

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

// --- КЛИЕНТ ДЛЯ LM STUDIO (ИСПРАВЛЕННЫЙ) ---
class LmStudioClient(private val baseUrl: String) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun generateStream(
        messages: List<Pair<String, String>>,
        systemPrompt: String,
        maxTokens: Int,
        callback: LlamaCallback
    ) {
        Thread {
            try {
                val messagesArray = JSONArray()
                messagesArray.put(JSONObject().put("role", "system").put("content", systemPrompt))
                for ((role, content) in messages) {
                    messagesArray.put(JSONObject().put("role", role).put("content", content))
                }
                val json = JSONObject().apply {
                    put("model", "local-model")
                    put("messages", messagesArray)
                    put("stream", true)
                    put("temperature", 0.7)
                    put("max_tokens", maxTokens)
                }
                val request = Request.Builder()
                    .url("$baseUrl/chat/completions")
                    .addHeader("Content-Type", "application/json")
                    .post(json.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                AppLogger.log("LM Studio: sending request to $baseUrl/chat/completions (max_tokens=$maxTokens)")
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        AppLogger.log("LM Studio error: ${response.code}")
                        callback.onComplete()
                        return@Thread
                    }
                    val source = response.body?.source() ?: return@Thread
                    while (!source.exhausted()) {
                        val line = source.readUtf8Line() ?: break
                        if (line.startsWith("data: ")) {
                            val data = line.removePrefix("data: ").trim()
                            if (data == "[DONE]") break
                            try {
                                val jsonObj = JSONObject(data)
                                val choices = jsonObj.optJSONArray("choices") ?: continue
                                if (choices.length() > 0) {
                                    val delta = choices.getJSONObject(0).optJSONObject("delta") ?: continue
                                    val content = delta.optString("content", "")
                                    if (content.isNotEmpty()) callback.onToken(content)
                                }
                            } catch (_: Exception) {}
                        }
                    }
                    callback.onComplete()
                }
            } catch (e: Exception) {
                AppLogger.log("LM Studio connection error: ${e.message}")
                callback.onComplete()
            }
        }.start()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    IskrinkaChatScreen()
                }
            }
        }
    }
}
