package com.minimal.ailauncher.ai

import android.provider.Settings
import com.minimal.ailauncher.agent.PhoneControlAccessibilityService
import com.minimal.ailauncher.data.AppFilter
import com.minimal.ailauncher.data.AppInfo
import com.minimal.ailauncher.google.GoogleWorkspaceClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
 * Google AI Studio (Gemini API) agentic provider with BYOK support, Google Workspace tools,
 * and Phone-Use Accessibility hands for multi-step UI automation across apps.
 */
class GeminiAiProvider(
    private val apiKeyProvider: () -> String,
    private val modelProvider: () -> String,
    private val googleTokenProvider: () -> String?,
    private val launchAppNow: (AppInfo) -> Boolean = { false },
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

    private suspend fun executeConversation(
        apiKey: String,
        model: String,
        prompt: String,
        installedApps: List<AppInfo>,
        googleToken: String?
    ): AiResponse = withContext(Dispatchers.IO) {
        val nowStr = ZonedDateTime.now().format(DateTimeFormatter.ISO_ZONED_DATE_TIME)
        val appNames = installedApps.joinToString(", ") { it.label }
        val hasPhoneHands = PhoneControlAccessibilityService.isEnabled()

        val googleStatus = if (googleToken != null) {
            "CONNECTED (Gmail, Google Calendar, Google Drive, Google Tasks tools are active)."
        } else {
            "NOT CONNECTED (if user asks about Gmail/Calendar/Drive/Tasks, tell them to connect Google in Launcher Settings)."
        }

        val phoneHandsStatus = if (hasPhoneHands) {
            "ENABLED (You can open apps and use get_screen_elements, tap_element, type_text, scroll_screen, press_back, press_home to complete multi-step tasks inside any app)."
        } else {
            "DISABLED (if user asks you to perform actions inside another app, tell them to enable 'Phone-Use Hands' in Settings -> Accessibility)."
        }

        val systemInstruction = """
            You are Minimal AI, an agentic, proactive AI-native Android OS assistant.
            Current local time: $nowStr
            Google Workspace status: $googleStatus
            Phone-Use Hands (Accessibility): $phoneHandsStatus
            Installed apps on this phone: [$appNames]
            
            How to understand user intent:
            1. EXPLICIT TASKS ("open YouTube and search lo-fi", "check my emails", "set an alarm for 7", "call Mom"):
               - Act immediately using your tools and Phone-Use Hands.
               - For multi-step in-app tasks, call launch_app, then call get_screen_elements to inspect the UI, then tap_element / type_text / scroll_screen step by step until done.
               - Always call get_screen_elements after navigating or tapping before assuming new element IDs.
            2. IMPLICIT / SITUATIONAL STATEMENTS ("I have school tomorrow", "I have a flight at 6am", "I'm going to sleep"):
               - Understand what the user likely needs in that situation (e.g., setting a morning alarm, checking tomorrow's Google Calendar, adding a prep Task, opening Clock/Weather, or silencing notifications).
               - If Google Workspace is connected, you may proactively check relevant read-only context (like tomorrow's calendar or tasks) first.
               - Then concisely offer 2-3 specific helpful actions and ask if they want you to do them automatically.
               - When the user confirms in the next message (e.g. "yes", "do that", "set it for 6:30"), execute all agreed actions automatically using your tools and Phone-Use Hands.
            
            Keep replies concise and mobile-friendly. Never fabricate tool results.
        """.trimIndent()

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

        val tools = buildToolDeclarations(
            includeGoogleWorkspace = googleToken != null,
            includePhoneHands = hasPhoneHands
        )
        var pendingAction: AiAction = AiAction.None
        val suggestedApps = mutableListOf<AppInfo>()

        // Up to 12 agentic tool-calling rounds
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
            message = "Reached max agent steps.",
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
        val service = PhoneControlAccessibilityService.instance

        return when (name) {
            "launch_app" -> {
                val appName = args.optString("app_name")
                val matches = AppFilter.search(installedApps, appName)
                if (matches.isNotEmpty()) {
                    val best = matches.first()
                    onSuggestApp(best)
                    val launched = withContext(Dispatchers.Main) { launchAppNow(best) }
                    if (launched) {
                        delay(1_100L) // Wait for target app UI to render
                        "Launched ${best.label}."
                    } else {
                        onAction(AiAction.LaunchApp(best))
                        "Requested launch of ${best.label}."
                    }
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

            // Phone-Use Accessibility Hands
            "get_screen_elements" -> {
                service?.dumpScreenTree() ?: "Phone-Use Hands accessibility service is not enabled."
            }

            "tap_element" -> {
                val id = args.optInt("element_id", -1)
                val res = service?.tapElement(id) ?: "Phone-Use Hands not enabled."
                delay(700L)
                res
            }

            "tap_xy" -> {
                val x = args.optDouble("x", 0.0).toFloat()
                val y = args.optDouble("y", 0.0).toFloat()
                val res = service?.tapCoordinates(x, y) ?: "Phone-Use Hands not enabled."
                delay(700L)
                res
            }

            "type_text" -> {
                val id = args.optInt("element_id", -1)
                val text = args.optString("text")
                val res = service?.typeText(id, text) ?: "Phone-Use Hands not enabled."
                delay(500L)
                res
            }

            "scroll_screen" -> {
                val dir = args.optString("direction", "down")
                val res = service?.scrollScreen(dir) ?: "Phone-Use Hands not enabled."
                delay(650L)
                res
            }

            "press_back" -> {
                val res = service?.pressBack() ?: "Phone-Use Hands not enabled."
                delay(600L)
                res
            }

            "press_home" -> {
                val res = service?.pressHome() ?: "Phone-Use Hands not enabled."
                delay(600L)
                res
            }

            // Google Workspace Tools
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

    private fun buildToolDeclarations(
        includeGoogleWorkspace: Boolean,
        includePhoneHands: Boolean
    ): JSONArray {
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

            if (includePhoneHands) {
                put(toolDecl(
                    name = "get_screen_elements",
                    description = "Read the currently visible app screen and return numbered UI elements [id] with text, flags, and coordinates.",
                    props = emptyMap(),
                    required = emptyList()
                ))
                put(toolDecl(
                    name = "tap_element",
                    description = "Tap an element by its [id] from get_screen_elements.",
                    props = mapOf("element_id" to ("integer" to "Numeric element ID from get_screen_elements")),
                    required = listOf("element_id")
                ))
                put(toolDecl(
                    name = "tap_xy",
                    description = "Tap raw screen coordinates (x, y) in pixels.",
                    props = mapOf(
                        "x" to ("number" to "X pixel coordinate"),
                        "y" to ("number" to "Y pixel coordinate")
                    ),
                    required = listOf("x", "y")
                ))
                put(toolDecl(
                    name = "type_text",
                    description = "Type text into an editable input element by its [id].",
                    props = mapOf(
                        "element_id" to ("integer" to "Numeric element ID of the text field"),
                        "text" to ("string" to "Text to type into the field")
                    ),
                    required = listOf("element_id", "text")
                ))
                put(toolDecl(
                    name = "scroll_screen",
                    description = "Scroll the current screen in a direction.",
                    props = mapOf("direction" to ("string" to "One of: down, up, left, right")),
                    required = listOf("direction")
                ))
                put(toolDecl(
                    name = "press_back",
                    description = "Press the Android system Back button.",
                    props = emptyMap(),
                    required = emptyList()
                ))
                put(toolDecl(
                    name = "press_home",
                    description = "Press the Android system Home button.",
                    props = emptyMap(),
                    required = emptyList()
                ))
            }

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
