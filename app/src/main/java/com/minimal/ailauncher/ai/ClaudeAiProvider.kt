package com.minimal.ailauncher.ai

import com.minimal.ailauncher.agent.PhoneControlAccessibilityService
import com.minimal.ailauncher.data.AppInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class ClaudeModelOption(
    val id: String,
    val displayName: String,
    val note: String = ""
)

/**
 * Anthropic Claude API (BYOK) agentic provider with Tool Use for phone control,
 * Phone-Use Hands, and all connected Google Workspace APIs.
 */
class ClaudeAiProvider(
    private val apiKeyProvider: () -> String,
    private val modelProvider: () -> String,
    private val googleTokenProvider: () -> String?,
    private val launchAppNow: (AppInfo) -> Boolean = { false },
    private val askGeminiDelegate: (suspend (String) -> String)? = null,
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

        val model = modelProvider().trim().ifEmpty { "claude-sonnet-5-5" }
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
                message = "Claude error: ${exc.localizedMessage ?: "Failed to reach Anthropic API."}"
            )
        }
    }

    suspend fun simplePrompt(prompt: String): String = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isEmpty()) return@withContext "Claude API key not configured."
        val model = modelProvider().trim().ifEmpty { "claude-sonnet-5-5" }
        val body = JSONObject().apply {
            put("model", model)
            put("max_tokens", 1024)
            put("messages", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("content", prompt)
            }))
        }
        val resp = postMessages(apiKey, body)
        val content = resp.optJSONArray("content") ?: return@withContext ""
        buildString {
            for (i in 0 until content.length()) {
                val block = content.getJSONObject(i)
                if (block.optString("type") == "text") {
                    append(block.optString("text"))
                }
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
        val systemPrompt = AgentTools.buildSystemInstruction(
            installedApps = installedApps,
            hasGoogleWorkspace = googleToken != null,
            hasPhoneHands = hasPhoneHands
        )

        val toolSpecs = AgentTools.buildToolSpecs(
            includeGoogleWorkspace = googleToken != null,
            includePhoneHands = hasPhoneHands,
            includeAskGemini = askGeminiDelegate != null
        )
        val toolsJson = JSONArray().apply {
            toolSpecs.forEach { put(it.toClaudeTool()) }
        }

        val messages = JSONArray().apply {
            val historySnapshot = synchronized(conversationHistory) { conversationHistory.toList() }
            for ((role, text) in historySnapshot) {
                put(JSONObject().apply {
                    put("role", role)
                    put("content", text)
                })
            }
            put(JSONObject().apply {
                put("role", "user")
                put("content", prompt)
            })
        }

        var pendingAction: AiAction = AiAction.None
        val suggestedApps = mutableListOf<AppInfo>()

        for (round in 0 until 12) {
            val body = JSONObject().apply {
                put("model", model)
                put("max_tokens", 1024)
                put("system", systemPrompt)
                put("tools", toolsJson)
                put("messages", messages)
            }

            val resp = postMessages(apiKey, body)
            val contentArray = resp.optJSONArray("content") ?: JSONArray()

            messages.put(JSONObject().apply {
                put("role", "assistant")
                put("content", contentArray)
            })

            val toolUses = mutableListOf<JSONObject>()
            val textParts = mutableListOf<String>()

            for (i in 0 until contentArray.length()) {
                val block = contentArray.getJSONObject(i)
                when (block.optString("type")) {
                    "tool_use" -> toolUses.add(block)
                    "text" -> textParts.add(block.optString("text"))
                }
            }

            if (toolUses.isEmpty()) {
                val finalMessage = textParts.joinToString("\n").trim().ifEmpty { "Done." }
                synchronized(conversationHistory) {
                    conversationHistory.addLast("user" to prompt)
                    conversationHistory.addLast("assistant" to finalMessage)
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

            val toolResults = JSONArray()
            for (use in toolUses) {
                val id = use.optString("id")
                val name = use.optString("name")
                val input = use.optJSONObject("input") ?: JSONObject()

                val output = AgentTools.executeTool(
                    name = name,
                    args = input,
                    installedApps = installedApps,
                    googleToken = googleToken,
                    launchAppNow = launchAppNow,
                    onAction = { action -> pendingAction = action },
                    onSuggestApp = { app -> suggestedApps.add(app) },
                    onAskGemini = askGeminiDelegate
                )

                toolResults.put(JSONObject().apply {
                    put("type", "tool_result")
                    put("tool_use_id", id)
                    put("content", output)
                })
            }

            messages.put(JSONObject().apply {
                put("role", "user")
                put("content", toolResults)
            })
        }

        AiResponse(
            message = "Reached max agent steps.",
            action = pendingAction,
            suggestedApps = suggestedApps.distinctBy { it.componentKey }.take(4)
        )
    }

    private fun postMessages(apiKey: String, body: JSONObject): JSONObject {
        val url = URL("https://api.anthropic.com/v1/messages")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("x-api-key", apiKey)
            setRequestProperty("anthropic-version", ANTHROPIC_VERSION)
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 45_000
        }
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) {
            val err = runCatching {
                JSONObject(text).optJSONObject("error")?.optString("message")
            }.getOrNull() ?: "HTTP $code"
            throw IllegalStateException(err)
        }
        return JSONObject(text)
    }

    companion object {
        private const val ANTHROPIC_VERSION = "2023-06-01"

        val RECOMMENDED_MODELS = listOf(
            ClaudeModelOption(
                id = "claude-sonnet-5-5",
                displayName = "Claude Sonnet 5.5",
                note = "Recommended — fastest balanced agentic intelligence"
            ),
            ClaudeModelOption(
                id = "claude-haiku-5-5",
                displayName = "Claude Haiku 5.5",
                note = "Lowest latency for quick commands"
            ),
            ClaudeModelOption(
                id = "claude-opus-5-5",
                displayName = "Claude Opus 5.5",
                note = "Deepest reasoning & complex tasks"
            )
        )

        suspend fun testApiKey(apiKey: String, model: String): Result<String> = withContext(Dispatchers.IO) {
            runCatching {
                val url = URL("https://api.anthropic.com/v1/messages")
                val body = JSONObject().apply {
                    put("model", model.trim())
                    put("max_tokens", 16)
                    put("messages", JSONArray().put(JSONObject().apply {
                        put("role", "user")
                        put("content", "Reply with only: OK")
                    }))
                }
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("x-api-key", apiKey.trim())
                    setRequestProperty("anthropic-version", ANTHROPIC_VERSION)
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

        suspend fun fetchAvailableModels(apiKey: String): Result<List<ClaudeModelOption>> =
            withContext(Dispatchers.IO) {
                runCatching {
                    val url = URL("https://api.anthropic.com/v1/models")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        setRequestProperty("x-api-key", apiKey.trim())
                        setRequestProperty("anthropic-version", ANTHROPIC_VERSION)
                        connectTimeout = 10_000
                        readTimeout = 15_000
                    }
                    val code = conn.responseCode
                    val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() } ?: ""
                    if (code !in 200..299) {
                        error("HTTP $code")
                    }
                    val data = JSONObject(text).optJSONArray("data") ?: JSONArray()
                    val list = mutableListOf<ClaudeModelOption>()
                    for (i in 0 until data.length()) {
                        val m = data.getJSONObject(i)
                        val id = m.optString("id")
                        val displayName = m.optString("display_name", id)
                        if (id.isNotBlank()) {
                            list.add(ClaudeModelOption(id = id, displayName = displayName))
                        }
                    }
                    list.ifEmpty { RECOMMENDED_MODELS }
                }
            }
    }
}
