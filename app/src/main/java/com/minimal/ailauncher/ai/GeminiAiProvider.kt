package com.minimal.ailauncher.ai

import android.provider.Settings
import com.minimal.ailauncher.data.AppFilter
import com.minimal.ailauncher.data.AppInfo
import com.minimal.ailauncher.google.GoogleWorkspaceClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

data class GeminiModelOption(
    val id: String,
    val displayName: String,
    val note: String = ""
)

/**
 * Google AI Studio (Gemini API) provider with BYOK support and Function Calling
 * for controlling installed apps, phone settings, and connected Google Workspace apps.
 */
class GeminiAiProvider(
    private val apiKeyProvider: () -> String,
    private val modelProvider: () -> String,
    private val googleTokenProvider: () -> String?,
    private val fallback: AiProvider = LocalIntentAiProvider()
) : AiProvider {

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

    private suspend fun executeConversation(
        apiKey: String,
        model: String,
        prompt: String,
        installedApps: List<AppInfo>,
        googleToken: String?
    ): AiResponse = withContext(Dispatchers.IO) {
        val nowStr = ZonedDateTime.now().format(DateTimeFormatter.ISO_ZONED_DATE_TIME)
        val appNames = installedApps.joinToString(", ") { it.label }
        val googleStatus = if (googleToken != null) {
            "CONNECTED (Gmail, Google Calendar, Google Drive, Google Tasks tools are active)."
        } else {
            "NOT CONNECTED (if user asks about Gmail/Calendar/Drive/Tasks, tell them to connect Google in Launcher Settings)."
        }

        val systemInstruction = """
            You are Minimal AI, the AI-native Android phone launcher assistant.
            Current local time: $nowStr
            Google Workspace status: $googleStatus
            Installed apps on this phone: [$appNames]
            
            Be concise, direct, and helpful (mobile screen). Use tools whenever the user wants to open an app, change phone settings, search the web, dial a number, or check/create Gmail, Calendar, Drive, or Tasks items.
        """.trimIndent()

        val contents = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            })
        }

        val tools = buildToolDeclarations(includeGoogleWorkspace = googleToken != null)
        var pendingAction: AiAction = AiAction.None
        val suggestedApps = mutableListOf<AppInfo>()

        // Up to 4 tool-calling rounds
        for (round in 0 until 4) {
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
                return@withContext AiResponse(
                    message = finalMessage,
                    action = pendingAction,
                    suggestedApps = suggestedApps.distinctBy { it.componentKey }.take(4)
                )
            }

            // Execute each function call and append functionResponse turn
            val responseParts = JSONArray()
            for (call in functionCalls) {
                val name = call.optString("name")
                val args = call.optJSONObject("args") ?: JSONObject()
                val toolOutput = executeTool(
                    name = name,
                    args = args,
                    installedApps = installedApps,
                    googleToken = googleToken,
                    onAction = { action -> pendingAction = action },
                    onSuggestApp = { app -> suggestedApps.add(app) }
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
            message = "Completed action.",
            action = pendingAction,
            suggestedApps = suggestedApps.distinctBy { it.componentKey }.take(4)
        )
    }

    private suspend fun executeTool(
        name: String,
        args: JSONObject,
        installedApps: List<AppInfo>,
        googleToken: String?,
        onAction: (AiAction) -> Unit,
        onSuggestApp: (AppInfo) -> Unit
    ): String {
        return when (name) {
            "launch_app" -> {
                val appName = args.optString("app_name")
                val matches = AppFilter.search(installedApps, appName)
                if (matches.isNotEmpty()) {
                    val best = matches.first()
                    onAction(AiAction.LaunchApp(best))
                    onSuggestApp(best)
                    "Launching ${best.label}."
                } else {
                    "App '$appName' is not installed on this device."
                }
            }

            "open_settings" -> {
                val type = args.optString("setting_type").lowercase()
                val (action, label) = when (type) {
                    "wifi" -> Settings.ACTION_WIFI_SETTINGS to "Wi-Fi"
                    "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS to "Bluetooth"
                    "display" -> Settings.ACTION_DISPLAY_SETTINGS to "Display"
                    "sound" -> Settings.ACTION_SOUND_SETTINGS to "Sound"
                    "battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS to "Battery"
                    else -> Settings.ACTION_SETTINGS to "System"
                }
                onAction(AiAction.OpenSettings(action, label))
                "Opening $label settings."
            }

            "web_search" -> {
                val query = args.optString("query")
                onAction(AiAction.WebSearch(query))
                "Prepared web search for '$query'."
            }

            "dial_number" -> {
                val number = args.optString("phone_number")
                onAction(AiAction.DialNumber(number))
                "Opening phone dialer for $number."
            }

            "search_gmail" -> {
                val token = googleToken ?: return "Google account not connected."
                GoogleWorkspaceClient.searchGmail(token, args.optString("query"))
            }

            "get_calendar_events" -> {
                val token = googleToken ?: return "Google account not connected."
                val days = args.optInt("days_ahead", 3)
                GoogleWorkspaceClient.listCalendarEvents(token, days)
            }

            "create_calendar_event" -> {
                val token = googleToken ?: return "Google account not connected."
                GoogleWorkspaceClient.createCalendarEvent(
                    accessToken = token,
                    title = args.optString("title"),
                    startIso = args.optString("start_iso"),
                    endIso = args.optString("end_iso")
                )
            }

            "search_drive" -> {
                val token = googleToken ?: return "Google account not connected."
                GoogleWorkspaceClient.searchDrive(token, args.optString("query"))
            }

            "list_tasks" -> {
                val token = googleToken ?: return "Google account not connected."
                GoogleWorkspaceClient.listTasks(token)
            }

            "create_task" -> {
                val token = googleToken ?: return "Google account not connected."
                GoogleWorkspaceClient.createTask(token, args.optString("title"))
            }

            else -> "Unknown tool: $name"
        }
    }

    private fun buildToolDeclarations(includeGoogleWorkspace: Boolean): JSONArray {
        val declarations = JSONArray().apply {
            put(toolDecl(
                name = "launch_app",
                description = "Launch an installed Android app by name.",
                props = mapOf("app_name" to ("string" to "Name of the app to open")),
                required = listOf("app_name")
            ))
            put(toolDecl(
                name = "open_settings",
                description = "Open an Android system settings page.",
                props = mapOf("setting_type" to ("string" to "One of: wifi, bluetooth, display, sound, battery, system")),
                required = listOf("setting_type")
            ))
            put(toolDecl(
                name = "web_search",
                description = "Open a Google web search in the browser.",
                props = mapOf("query" to ("string" to "Search query")),
                required = listOf("query")
            ))
            put(toolDecl(
                name = "dial_number",
                description = "Open the phone dialer with a phone number.",
                props = mapOf("phone_number" to ("string" to "Phone number to dial")),
                required = listOf("phone_number")
            ))

            if (includeGoogleWorkspace) {
                put(toolDecl(
                    name = "search_gmail",
                    description = "Search the user's Gmail inbox.",
                    props = mapOf("query" to ("string" to "Gmail search query (e.g. from:alex, unread, flight)")),
                    required = listOf("query")
                ))
                put(toolDecl(
                    name = "get_calendar_events",
                    description = "List upcoming events from Google Calendar.",
                    props = mapOf("days_ahead" to ("integer" to "Number of days ahead to fetch (default 3)")),
                    required = emptyList()
                ))
                put(toolDecl(
                    name = "create_calendar_event",
                    description = "Create a new event on Google Calendar.",
                    props = mapOf(
                        "title" to ("string" to "Event title"),
                        "start_iso" to ("string" to "Start time in ISO-8601 format with timezone offset"),
                        "end_iso" to ("string" to "End time in ISO-8601 format with timezone offset")
                    ),
                    required = listOf("title", "start_iso", "end_iso")
                ))
                put(toolDecl(
                    name = "search_drive",
                    description = "Search files in Google Drive.",
                    props = mapOf("query" to ("string" to "File name keyword")),
                    required = listOf("query")
                ))
                put(toolDecl(
                    name = "list_tasks",
                    description = "List pending tasks from Google Tasks.",
                    props = emptyMap(),
                    required = emptyList()
                ))
                put(toolDecl(
                    name = "create_task",
                    description = "Create a new task in Google Tasks.",
                    props = mapOf("title" to ("string" to "Task title")),
                    required = listOf("title")
                ))
            }
        }

        return JSONArray().put(JSONObject().put("functionDeclarations", declarations))
    }

    private fun toolDecl(
        name: String,
        description: String,
        props: Map<String, Pair<String, String>>,
        required: List<String>
    ): JSONObject {
        val propertiesJson = JSONObject()
        for ((key, spec) in props) {
            propertiesJson.put(key, JSONObject().apply {
                put("type", spec.first)
                put("description", spec.second)
            })
        }
        return JSONObject().apply {
            put("name", name)
            put("description", description)
            if (props.isNotEmpty()) {
                put("parameters", JSONObject().apply {
                    put("type", "object")
                    put("properties", propertiesJson)
                    if (required.isNotEmpty()) {
                        put("required", JSONArray(required))
                    }
                })
            }
        }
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
