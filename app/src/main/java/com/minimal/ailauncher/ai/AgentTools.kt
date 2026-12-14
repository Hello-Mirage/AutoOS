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
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

data class ToolPropSpec(
    val type: String,
    val description: String
)

data class AgentToolSpec(
    val name: String,
    val description: String,
    val properties: Map<String, ToolPropSpec> = emptyMap(),
    val required: List<String> = emptyList()
) {
    fun toGeminiDeclaration(): JSONObject {
        val propsJson = JSONObject()
        for ((key, spec) in properties) {
            propsJson.put(key, JSONObject().apply {
                put("type", spec.type)
                put("description", spec.description)
            })
        }
        return JSONObject().apply {
            put("name", name)
            put("description", description)
            if (properties.isNotEmpty()) {
                put("parameters", JSONObject().apply {
                    put("type", "object")
                    put("properties", propsJson)
                    if (required.isNotEmpty()) {
                        put("required", JSONArray(required))
                    }
                })
            }
        }
    }

    fun toClaudeTool(): JSONObject {
        val propsJson = JSONObject()
        for ((key, spec) in properties) {
            propsJson.put(key, JSONObject().apply {
                put("type", spec.type)
                put("description", spec.description)
            })
        }
        return JSONObject().apply {
            put("name", name)
            put("description", description)
            put("input_schema", JSONObject().apply {
                put("type", "object")
                put("properties", propsJson)
                if (required.isNotEmpty()) {
                    put("required", JSONArray(required))
                }
            })
        }
    }
}

/**
 * Shared system prompt, tool schemas, and tool execution harness used by both Claude and Gemini.
 */
object AgentTools {

    fun buildSystemInstruction(
        installedApps: List<AppInfo>,
        hasGoogleWorkspace: Boolean,
        hasPhoneHands: Boolean
    ): String {
        val nowStr = ZonedDateTime.now().format(DateTimeFormatter.ISO_ZONED_DATE_TIME)
        val appNames = installedApps.joinToString(", ") { it.label }

        val googleStatus = if (hasGoogleWorkspace) {
            "CONNECTED (Gmail search/send, Calendar, Drive, Sheets, Docs, Tasks, Contacts tools are active)."
        } else {
            "NOT CONNECTED (if user asks about Gmail/Calendar/Drive/Sheets/Docs/Tasks/Contacts, tell them to connect Google in Settings)."
        }

        val phoneHandsStatus = if (hasPhoneHands) {
            "ENABLED (You can open apps and use get_screen_elements, tap_element, type_text, scroll_screen, press_back, press_home to operate any app)."
        } else {
            "DISABLED (if user asks to act inside another app, tell them to enable 'Phone-Use Hands' in Settings -> Accessibility)."
        }

        return """
            You are Minimal AI, an agentic, proactive AI-native Android OS assistant.
            Current local time: $nowStr
            Google Workspace status: $googleStatus
            Phone-Use Hands (Accessibility): $phoneHandsStatus
            Installed apps on this phone: [$appNames]

            How to understand user intent:
            1. EXPLICIT TASKS ("open YouTube and search lo-fi", "send email", "update my sheet", "set an alarm for 7"):
               - Act immediately using your tools and Phone-Use Hands.
               - For multi-step in-app tasks, call launch_app, then call get_screen_elements to inspect the UI, then tap_element / type_text / scroll_screen step by step until done.
               - Always call get_screen_elements after navigating or tapping before assuming new element IDs.
            2. IMPLICIT / SITUATIONAL STATEMENTS ("I have school tomorrow", "I have a flight at 6am", "I'm going to sleep"):
               - Understand what the user likely needs in that situation (e.g., setting a morning alarm, checking tomorrow's Google Calendar, adding a prep Task, opening Clock/Weather, or silencing notifications).
               - If Google Workspace is connected, proactively check relevant read-only context (like tomorrow's calendar or tasks) first.
               - Then concisely offer 2-3 specific helpful actions and ask if they want you to do them automatically.
               - When the user confirms in the next message (e.g. "yes", "do that", "set it for 6:30"), execute all agreed actions automatically using your tools and Phone-Use Hands.

            Keep replies concise and mobile-friendly. Never fabricate tool results.
        """.trimIndent()
    }

    fun buildToolSpecs(
        includeGoogleWorkspace: Boolean,
        includePhoneHands: Boolean,
        includeAskClaude: Boolean = false,
        includeAskGemini: Boolean = false
    ): List<AgentToolSpec> = buildList {
        add(AgentToolSpec(
            name = "launch_app",
            description = "Launch an installed Android app by name.",
            properties = mapOf("app_name" to ToolPropSpec("string", "Name of the app to open")),
            required = listOf("app_name")
        ))
        add(AgentToolSpec(
            name = "open_settings",
            description = "Open an Android system settings page.",
            properties = mapOf("setting_type" to ToolPropSpec("string", "One of: wifi, bluetooth, display, sound, battery, system")),
            required = listOf("setting_type")
        ))
        add(AgentToolSpec(
            name = "web_search",
            description = "Open a Google web search in the browser.",
            properties = mapOf("query" to ToolPropSpec("string", "Search query")),
            required = listOf("query")
        ))
        add(AgentToolSpec(
            name = "dial_number",
            description = "Open the phone dialer with a phone number.",
            properties = mapOf("phone_number" to ToolPropSpec("string", "Phone number to dial")),
            required = listOf("phone_number")
        ))

        if (includePhoneHands) {
            add(AgentToolSpec(
                name = "get_screen_elements",
                description = "Read the currently visible app screen and return numbered UI elements [id] with text, flags, and coordinates."
            ))
            add(AgentToolSpec(
                name = "tap_element",
                description = "Tap an element by its [id] from get_screen_elements.",
                properties = mapOf("element_id" to ToolPropSpec("integer", "Numeric element ID from get_screen_elements")),
                required = listOf("element_id")
            ))
            add(AgentToolSpec(
                name = "tap_xy",
                description = "Tap raw screen coordinates (x, y) in pixels.",
                properties = mapOf(
                    "x" to ToolPropSpec("number", "X pixel coordinate"),
                    "y" to ToolPropSpec("number", "Y pixel coordinate")
                ),
                required = listOf("x", "y")
            ))
            add(AgentToolSpec(
                name = "type_text",
                description = "Type text into an editable input element by its [id].",
                properties = mapOf(
                    "element_id" to ToolPropSpec("integer", "Numeric element ID of the text field"),
                    "text" to ToolPropSpec("string", "Text to type into the field")
                ),
                required = listOf("element_id", "text")
            ))
            add(AgentToolSpec(
                name = "scroll_screen",
                description = "Scroll the current screen in a direction.",
                properties = mapOf("direction" to ToolPropSpec("string", "One of: down, up, left, right")),
                required = listOf("direction")
            ))
            add(AgentToolSpec(
                name = "press_back",
                description = "Press the Android system Back button."
            ))
            add(AgentToolSpec(
                name = "press_home",
                description = "Press the Android system Home button."
            ))
        }

        if (includeGoogleWorkspace) {
            add(AgentToolSpec(
                name = "search_gmail",
                description = "Search the user's Gmail inbox.",
                properties = mapOf("query" to ToolPropSpec("string", "Gmail search query (e.g. from:alex, unread, flight)")),
                required = listOf("query")
            ))
            add(AgentToolSpec(
                name = "send_gmail",
                description = "Send an email via Gmail.",
                properties = mapOf(
                    "to" to ToolPropSpec("string", "Recipient email address"),
                    "subject" to ToolPropSpec("string", "Email subject"),
                    "body" to ToolPropSpec("string", "Plain text email body")
                ),
                required = listOf("to", "subject", "body")
            ))
            add(AgentToolSpec(
                name = "get_calendar_events",
                description = "List upcoming events from Google Calendar.",
                properties = mapOf("days_ahead" to ToolPropSpec("integer", "Number of days ahead to fetch (default 3)")),
                required = emptyList()
            ))
            add(AgentToolSpec(
                name = "create_calendar_event",
                description = "Create a new event on Google Calendar.",
                properties = mapOf(
                    "title" to ToolPropSpec("string", "Event title"),
                    "start_iso" to ToolPropSpec("string", "Start time in ISO-8601 format with timezone offset"),
                    "end_iso" to ToolPropSpec("string", "End time in ISO-8601 format with timezone offset")
                ),
                required = listOf("title", "start_iso", "end_iso")
            ))
            add(AgentToolSpec(
                name = "search_drive",
                description = "Search files in Google Drive (returns file IDs for Sheets/Docs).",
                properties = mapOf("query" to ToolPropSpec("string", "File name keyword")),
                required = listOf("query")
            ))
            add(AgentToolSpec(
                name = "read_sheet",
                description = "Read cells from a Google Spreadsheet.",
                properties = mapOf(
                    "spreadsheet_id" to ToolPropSpec("string", "Google Sheet ID"),
                    "range" to ToolPropSpec("string", "A1 notation range, e.g. Sheet1!A1:D20")
                ),
                required = listOf("spreadsheet_id", "range")
            ))
            add(AgentToolSpec(
                name = "append_sheet",
                description = "Append a row of values to a Google Spreadsheet.",
                properties = mapOf(
                    "spreadsheet_id" to ToolPropSpec("string", "Google Sheet ID"),
                    "range" to ToolPropSpec("string", "Target sheet/range, e.g. Sheet1!A:D"),
                    "values_csv" to ToolPropSpec("string", "Comma-separated cell values for the row")
                ),
                required = listOf("spreadsheet_id", "range", "values_csv")
            ))
            add(AgentToolSpec(
                name = "read_doc",
                description = "Read text content from a Google Doc.",
                properties = mapOf("document_id" to ToolPropSpec("string", "Google Doc ID")),
                required = listOf("document_id")
            ))
            add(AgentToolSpec(
                name = "create_doc",
                description = "Create a new Google Doc with optional initial text.",
                properties = mapOf(
                    "title" to ToolPropSpec("string", "Document title"),
                    "body" to ToolPropSpec("string", "Initial document text")
                ),
                required = listOf("title")
            ))
            add(AgentToolSpec(
                name = "list_tasks",
                description = "List pending tasks from Google Tasks."
            ))
            add(AgentToolSpec(
                name = "create_task",
                description = "Create a new task in Google Tasks.",
                properties = mapOf("title" to ToolPropSpec("string", "Task title")),
                required = listOf("title")
            ))
            add(AgentToolSpec(
                name = "search_contacts",
                description = "Search Google Contacts for a person's email or phone number.",
                properties = mapOf("query" to ToolPropSpec("string", "Person's name")),
                required = listOf("query")
            ))
        }

        if (includeAskClaude) {
            add(AgentToolSpec(
                name = "ask_claude",
                description = "Delegate a reasoning, writing, coding, or analysis prompt to Claude.",
                properties = mapOf("prompt" to ToolPropSpec("string", "Prompt to send to Claude")),
                required = listOf("prompt")
            ))
        }

        if (includeAskGemini) {
            add(AgentToolSpec(
                name = "ask_gemini",
                description = "Delegate a prompt to Gemini.",
                properties = mapOf("prompt" to ToolPropSpec("string", "Prompt to send to Gemini")),
                required = listOf("prompt")
            ))
        }
    }

    suspend fun executeTool(
        name: String,
        args: JSONObject,
        installedApps: List<AppInfo>,
        googleToken: String?,
        launchAppNow: (AppInfo) -> Boolean,
        onAction: (AiAction) -> Unit,
        onSuggestApp: (AppInfo) -> Unit,
        onAskClaude: (suspend (String) -> String)? = null,
        onAskGemini: (suspend (String) -> String)? = null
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
                        delay(1_100L)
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

            // Phone-Use Hands
            "get_screen_elements" -> service?.dumpScreenTree() ?: "Phone-Use Hands not enabled."
            "tap_element" -> {
                val res = service?.tapElement(args.optInt("element_id", -1)) ?: "Phone-Use Hands not enabled."
                delay(700L)
                res
            }
            "tap_xy" -> {
                val res = service?.tapCoordinates(
                    args.optDouble("x", 0.0).toFloat(),
                    args.optDouble("y", 0.0).toFloat()
                ) ?: "Phone-Use Hands not enabled."
                delay(700L)
                res
            }
            "type_text" -> {
                val res = service?.typeText(args.optInt("element_id", -1), args.optString("text"))
                    ?: "Phone-Use Hands not enabled."
                delay(500L)
                res
            }
            "scroll_screen" -> {
                val res = service?.scrollScreen(args.optString("direction", "down"))
                    ?: "Phone-Use Hands not enabled."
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
            "send_gmail" -> {
                val token = googleToken ?: return "Google account not connected."
                GoogleWorkspaceClient.sendGmail(
                    token,
                    args.optString("to"),
                    args.optString("subject"),
                    args.optString("body")
                )
            }
            "get_calendar_events" -> {
                val token = googleToken ?: return "Google account not connected."
                GoogleWorkspaceClient.listCalendarEvents(token, args.optInt("days_ahead", 3))
            }
            "create_calendar_event" -> {
                val token = googleToken ?: return "Google account not connected."
                GoogleWorkspaceClient.createCalendarEvent(
                    token,
                    args.optString("title"),
                    args.optString("start_iso"),
                    args.optString("end_iso")
                )
            }
            "search_drive" -> {
                val token = googleToken ?: return "Google account not connected."
                GoogleWorkspaceClient.searchDrive(token, args.optString("query"))
            }
            "read_sheet" -> {
                val token = googleToken ?: return "Google account not connected."
                GoogleWorkspaceClient.readSheet(
                    token,
                    args.optString("spreadsheet_id"),
                    args.optString("range")
                )
            }
            "append_sheet" -> {
                val token = googleToken ?: return "Google account not connected."
                val row = args.optString("values_csv").split(',').map { it.trim() }
                GoogleWorkspaceClient.appendSheet(
                    token,
                    args.optString("spreadsheet_id"),
                    args.optString("range"),
                    row
                )
            }
            "read_doc" -> {
                val token = googleToken ?: return "Google account not connected."
                GoogleWorkspaceClient.readDoc(token, args.optString("document_id"))
            }
            "create_doc" -> {
                val token = googleToken ?: return "Google account not connected."
                GoogleWorkspaceClient.createDoc(
                    token,
                    args.optString("title"),
                    args.optString("body", "")
                )
            }
            "list_tasks" -> {
                val token = googleToken ?: return "Google account not connected."
                GoogleWorkspaceClient.listTasks(token)
            }
            "create_task" -> {
                val token = googleToken ?: return "Google account not connected."
                GoogleWorkspaceClient.createTask(token, args.optString("title"))
            }
            "search_contacts" -> {
                val token = googleToken ?: return "Google account not connected."
                GoogleWorkspaceClient.searchContacts(token, args.optString("query"))
            }

            // Cross-model delegation
            "ask_claude" -> {
                onAskClaude?.invoke(args.optString("prompt")) ?: "Claude API key not configured."
            }
            "ask_gemini" -> {
                onAskGemini?.invoke(args.optString("prompt")) ?: "Gemini API key not configured."
            }

            else -> "Unknown tool: $name"
        }
    }
}
