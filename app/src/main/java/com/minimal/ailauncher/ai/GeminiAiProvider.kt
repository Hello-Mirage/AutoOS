package com.minimal.ailauncher.ai

import com.minimal.ailauncher.agent.PhoneControlAccessibilityService
import com.minimal.ailauncher.data.AppInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class GeminiModelOption(
    val id: String,
    val displayName: String,
    val note: String = ""
)

/**
 * Google AI Studio (Gemini API) agentic provider with BYOK support, Google Workspace tools,
 * Phone-Use Accessibility hands, and optional Claude delegation.
 */
class GeminiAiProvider(
    private val apiKeyProvider: () -> String,
    private val modelProvider: () -> String,
    private val googleTokenProvider: () -> String?,
    private val launchAppNow: (AppInfo) -> Boolean = { false },
    private val askClaudeDelegate: (suspend (String) -> String)? = null,
    private val fallback: AiProvider = LocalIntentAiProvider()
) : AiProvider {

    private val conversationHistory = ArrayDeque<Pair<String, String>>()

    fun clearHistory() {
        synchronized(conversationHistory) {
            conversationHistory.clear()
        }
    }

    override suspend fun respond(prompt: String, installedApps: List<AppInfo>): AiResponse {
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isEmpty()) {
            return fallback.respond(prompt, installedApps)
        }

        val model = modelProvider().trim().ifEmpty { "gemini-3.5-flash" }
        val googleToken = googleTokenProvider()?.takeIf { it.isNotBlank() }

        return runCatching {
            executeConversation(
                apiKey = apiKey,
                model = model,
                prompt = prompt,
                installedApps = installedApps,
                googleToken = googleToken
            )
        }.getOrElse { exc ->
            AiResponse(
                message = "AI error: ${exc.localizedMessage ?: "Failed to reach Gemini API."}"
            )
        }
    }

    suspend fun simplePrompt(prompt: String): String = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isEmpty()) return@withContext "Gemini API key not configured."
        val model = modelProvider().trim().ifEmpty { "gemini-3.5-flash" }
        val body = JSONObject().put(
            "contents",
            JSONArray().put(
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            )
        )
        val resp = postGenerateContent(apiKey, model, body)
        val parts = resp.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts") ?: return@withContext ""
        buildString {
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (p.has("text")) append(p.getString("text"))
            }
        }.trim()
    }

    private suspend fun executeConversation(
        apiKey: String,
        model: String,
        prompt: String,
        installedApps: List<AppInfo>,
        googleToken: String?
    ): AiResponse = withContext(Dispatchers.IO) {
        val hasPhoneHands = PhoneControlAccessibilityService.isEnabled()
        val systemInstruction = AgentTools.buildSystemInstruction(
            installedApps = installedApps,
            hasGoogleWorkspace = googleToken != null,
            hasPhoneHands = hasPhoneHands
        )

        val contents = JSONArray().apply {
            val historySnapshot = synchronized(conversationHistory) { conversationHistory.toList() }
            for ((role, text) in historySnapshot) {
                put(JSONObject().apply {
                    put("role", role)
                    put("parts", JSONArray().put(JSONObject().put("text", text)))
                })
            }
            put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            })
        }

        val toolSpecs = AgentTools.buildToolSpecs(
            includeGoogleWorkspace = googleToken != null,
            includePhoneHands = hasPhoneHands,
            includeAskClaude = askClaudeDelegate != null
        )
        val declarations = JSONArray().apply {
            toolSpecs.forEach { put(it.toGeminiDeclaration()) }
        }
        val tools = JSONArray().put(JSONObject().put("functionDeclarations", declarations))

        var pendingAction: AiAction = AiAction.None
        val suggestedApps = mutableListOf<AppInfo>()

        for (round in 0 until 12) {
            val requestBody = JSONObject().apply {
                put("system_instruction", JSONObject().put(
                    "parts", JSONArray().put(JSONObject().put("text", systemInstruction))
                ))
                put("contents", contents)
                put("tools", tools)
            }

            val responseJson = postGenerateContent(apiKey, model, requestBody)
            val candidate = responseJson.optJSONArray("candidates")?.optJSONObject(0)
                ?: return@withContext AiResponse(message = "No response from Gemini.")
            val content = candidate.optJSONObject("content")
                ?: return@withContext AiResponse(message = "Empty response from Gemini.")
            val parts = content.optJSONArray("parts") ?: JSONArray()

            contents.put(content)

            val functionCalls = mutableListOf<JSONObject>()
            val textParts = mutableListOf<String>()

            for (i in 0 until parts.length()) {
                val part = parts.getJSONObject(i)
                if (part.has("functionCall")) {
                    functionCalls.add(part.getJSONObject("functionCall"))
                } else if (part.has("text")) {
                    textParts.add(part.getString("text"))
                }
            }

            if (functionCalls.isEmpty()) {
                val finalMessage = textParts.joinToString("\n").trim().ifEmpty { "Done." }
                synchronized(conversationHistory) {
                    conversationHistory.addLast("user" to prompt)
                    conversationHistory.addLast("model" to finalMessage)
                    while (conversationHistory.size > 10) {
                        conversationHistory.removeFirst()
                    }
                }
                return@withContext AiResponse(
                    message = finalMessage,
                    action = pendingAction,
                    suggestedApps = suggestedApps.distinctBy { it.componentKey }.take(4)
                )
            }

            val responseParts = JSONArray()
            for (call in functionCalls) {
                val name = call.optString("name")
                val args = call.optJSONObject("args") ?: JSONObject()
                val toolOutput = AgentTools.executeTool(
                    name = name,
                    args = args,
                    installedApps = installedApps,
                    googleToken = googleToken,
                    launchAppNow = launchAppNow,
                    onAction = { action -> pendingAction = action },
                    onSuggestApp = { app -> suggestedApps.add(app) },
                    onAskClaude = askClaudeDelegate
                )

                responseParts.put(JSONObject().apply {
                    put("functionResponse", JSONObject().apply {
                        put("name", name)
                        put("response", JSONObject().put("result", toolOutput))
                    })
                })
            }

            contents.put(JSONObject().apply {
                put("role", "user")
                put("parts", responseParts)
            })
        }

        AiResponse(
            message = "Reached max agent steps.",
            action = pendingAction,
            suggestedApps = suggestedApps.distinctBy { it.componentKey }.take(4)
        )
    }

    private fun postGenerateContent(apiKey: String, model: String, body: JSONObject): JSONObject {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 30_000
        }
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val responseText = stream?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) {
            val errMsg = runCatching {
                JSONObject(responseText).optJSONObject("error")?.optString("message")
            }.getOrNull() ?: "HTTP $code"
            throw IllegalStateException(errMsg)
        }
        return JSONObject(responseText)
    }

    companion object {
        val RECOMMENDED_MODELS = listOf(
            GeminiModelOption(
                id = "gemini-3.5-flash",
                displayName = "Gemini 3.5 Flash",
                note = "Recommended — fastest balanced speed & tool calling"
            ),
            GeminiModelOption(
                id = "gemini-3.5-flash-lite",
                displayName = "Gemini 3.5 Flash-Lite",
                note = "Ultra-low latency & lowest cost"
            ),
            GeminiModelOption(
                id = "gemini-3.1-pro",
                displayName = "Gemini 3.1 Pro",
                note = "Deepest reasoning for complex requests"
            )
        )

        suspend fun testApiKey(apiKey: String, model: String): Result<String> = withContext(Dispatchers.IO) {
            runCatching {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${apiKey.trim()}")
                val body = JSONObject().put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put(
                            "parts",
                            JSONArray().put(JSONObject().put("text", "Reply with only: OK"))
                        )
                    )
                )
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    doOutput = true
                    connectTimeout = 10_000
                    readTimeout = 15_000
                }
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() } ?: ""
                if (code !in 200..299) {
                    val err = runCatching {
                        JSONObject(text).optJSONObject("error")?.optString("message")
                    }.getOrNull() ?: "HTTP $code"
                    error(err)
                }
                "Connected to $model"
            }
        }

        suspend fun fetchAvailableModels(apiKey: String): Result<List<GeminiModelOption>> =
            withContext(Dispatchers.IO) {
                runCatching {
                    val url = URL("https://generativelanguage.googleapis.com/v1beta/models?key=${apiKey.trim()}")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 10_000
                        readTimeout = 15_000
                    }
                    val code = conn.responseCode
                    val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() } ?: ""
                    if (code !in 200..299) {
                        error("HTTP $code")
                    }
                    val models = JSONObject(text).optJSONArray("models") ?: JSONArray()
                    val list = mutableListOf<GeminiModelOption>()
                    for (i in 0 until models.length()) {
                        val m = models.getJSONObject(i)
                        val methods = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                        if (methods.contains("generateContent")) {
                            val rawName = m.optString("name").removePrefix("models/")
                            val displayName = m.optString("displayName", rawName)
                            if (rawName.contains("gemini")) {
                                list.add(GeminiModelOption(id = rawName, displayName = displayName))
                            }
                        }
                    }
                    list.ifEmpty { RECOMMENDED_MODELS }
                }
            }
    }
}
