package com.minimal.ailauncher.ai

import android.provider.Settings
import com.minimal.ailauncher.data.AppFilter
import com.minimal.ailauncher.data.AppInfo
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Actionable result returned by an [AiProvider] for a user prompt.
 */
sealed interface AiAction {
    data class LaunchApp(val app: AppInfo) : AiAction
    data class OpenSettings(val settingsAction: String, val label: String) : AiAction
    data class WebSearch(val query: String) : AiAction
    data class DialNumber(val phoneNumber: String) : AiAction
    data object OpenAllApps : AiAction
    data object None : AiAction
}

data class AiResponse(
    val message: String,
    val action: AiAction = AiAction.None,
    val suggestedApps: List<AppInfo> = emptyList()
)

/**
 * Abstraction for the launcher's AI-native command & assistant layer.
 * Swap or wrap [LocalIntentAiProvider] with an on-device or cloud LLM provider (e.g. Gemini API).
 */
interface AiProvider {
    suspend fun respond(prompt: String, installedApps: List<AppInfo>): AiResponse
}

/**
 * Fast, zero-latency local intent router & math/command engine.
 * Handles natural-language app launching, system settings, quick math, and web search.
 */
class LocalIntentAiProvider : AiProvider {

    override suspend fun respond(prompt: String, installedApps: List<AppInfo>): AiResponse {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) {
            return AiResponse(message = "Type an app name, a quick calculation, or a command.")
        }

        val lower = trimmed.lowercase()

        // 1. All apps command
        if (lower in setOf("all apps", "apps", "drawer", "show apps", "list apps")) {
            return AiResponse(
                message = "Opening all ${installedApps.size} apps.",
                action = AiAction.OpenAllApps
            )
        }

        // 2. Quick math evaluation (e.g. "24 * 7", "calc 120 / 4")
        val mathCandidate = lower.removePrefix("calc ").removePrefix("calculate ").trim()
        evaluateSimpleMath(mathCandidate)?.let { result ->
            return AiResponse(message = "$mathCandidate = $result")
        }

        // 3. System settings shortcuts
        matchSettingsIntent(lower)?.let { (settingsAction, label) ->
            return AiResponse(
                message = "Opening $label settings.",
                action = AiAction.OpenSettings(settingsAction, label)
            )
        }

        // 4. Explicit web search
        val searchPrefixes = listOf("search ", "google ", "look up ", "find online ")
        for (prefix in searchPrefixes) {
            if (lower.startsWith(prefix)) {
                val query = trimmed.substring(prefix.length).trim()
                if (query.isNotEmpty()) {
                    return AiResponse(
                        message = "Searching the web for \"$query\".",
                        action = AiAction.WebSearch(query)
                    )
                }
            }
        }

        // 5. Natural-language app launch ("open spotify", "launch camera", "start gmail")
        val launchPrefixes = listOf("open ", "launch ", "start ", "run ")
        val appQuery = launchPrefixes.firstOrNull { lower.startsWith(it) }
            ?.let { trimmed.substring(it.length).trim() }
            ?: trimmed

        val matches = AppFilter.search(installedApps, appQuery)
        if (matches.isNotEmpty()) {
            val best = matches.first()
            return if (matches.size == 1 || best.label.equals(appQuery, ignoreCase = true)) {
                AiResponse(
                    message = "Launching ${best.label}.",
                    action = AiAction.LaunchApp(best),
                    suggestedApps = matches.take(3)
                )
            } else {
                AiResponse(
                    message = "Found ${matches.size} matching apps. Tap to launch ${best.label} or pick below.",
                    suggestedApps = matches.take(4)
                )
            }
        }

        // 6. Fallback response with web search option
        return AiResponse(
            message = "No matching app found for \"$trimmed\". Tap below to search the web, or connect a cloud/on-device LLM in AiProvider for full conversational answers.",
            action = AiAction.WebSearch(trimmed)
        )
    }

    private fun matchSettingsIntent(lower: String): Pair<String, String>? {
        return when {
            lower == "wifi" || lower == "wi-fi" || lower.contains("wifi settings") ->
                Settings.ACTION_WIFI_SETTINGS to "Wi-Fi"
            lower == "bluetooth" || lower.contains("bluetooth settings") ->
                Settings.ACTION_BLUETOOTH_SETTINGS to "Bluetooth"
            lower == "settings" || lower == "open settings" ->
                Settings.ACTION_SETTINGS to "System"
            lower == "display" || lower == "brightness" ->
                Settings.ACTION_DISPLAY_SETTINGS to "Display"
            lower == "sound" || lower == "volume" ->
                Settings.ACTION_SOUND_SETTINGS to "Sound"
            lower == "battery" ->
                Settings.ACTION_BATTERY_SAVER_SETTINGS to "Battery"
            else -> null
        }
    }

    companion object {
        private val MATH_REGEX = Regex("""^\s*(-?\d+(?:\.\d+)?)\s*([+\-*/])\s*(-?\d+(?:\.\d+)?)\s*$""")

        fun evaluateSimpleMath(expr: String): String? {
            val match = MATH_REGEX.matchEntire(expr) ?: return null
            val left = match.groupValues[1].toBigDecimalOrNull() ?: return null
            val op = match.groupValues[2]
            val right = match.groupValues[3].toBigDecimalOrNull() ?: return null

            val result = when (op) {
                "+" -> left.add(right)
                "-" -> left.subtract(right)
                "*" -> left.multiply(right)
                "/" -> {
                    if (right.compareTo(BigDecimal.ZERO) == 0) return "undefined (division by 0)"
                    left.divide(right, 6, RoundingMode.HALF_UP)
                }
                else -> return null
            }
            return result.stripTrailingZeros().toPlainString()
        }
    }
}
