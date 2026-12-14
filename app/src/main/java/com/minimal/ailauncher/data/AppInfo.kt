package com.minimal.ailauncher.data

import android.content.ComponentName
import androidx.compose.runtime.Immutable

/**
 * Immutable, Compose-stable representation of an installed launchable application.
 * Precomputes lowercase and word tokens once to keep search filtering allocation-free.
 */
@Immutable
data class AppInfo(
    val label: String,
    val packageName: String,
    val activityName: String,
    val isSystemApp: Boolean
) {
    val componentKey: String = "$packageName/$activityName"

    val componentName: ComponentName
        get() = ComponentName(packageName, activityName)

    val labelLower: String = label.lowercase()

    val wordsLower: List<String> = labelLower.split(' ', '-', '_', '.')

    val sectionLetter: Char = run {
        val first = label.trim().firstOrNull()?.uppercaseChar() ?: '#'
        if (first in 'A'..'Z') first else '#'
    }
}

/**
 * Pure filtering and ranking helpers for installed apps.
 */
object AppFilter {

    /**
     * Filters and ranks [apps] against [query] using precomputed lowercase tokens.
     */
    fun search(apps: List<AppInfo>, query: String): List<AppInfo> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return apps

        val normalizedQuery = trimmed.lowercase()
        val scored = ArrayList<Pair<AppInfo, Int>>(apps.size.coerceAtMost(32))
        for (app in apps) {
            val score = matchScore(app, normalizedQuery)
            if (score > 0) {
                scored.add(app to score)
            }
        }
        scored.sortWith(
            compareByDescending<Pair<AppInfo, Int>> { it.second }
                .thenBy { it.first.labelLower }
        )
        return scored.map { it.first }
    }

    private fun matchScore(app: AppInfo, queryLower: String): Int {
        val labelLower = app.labelLower
        if (labelLower == queryLower) return 100
        if (labelLower.startsWith(queryLower)) return 80
        if (app.wordsLower.any { it.startsWith(queryLower) }) return 60
        if (labelLower.contains(queryLower)) return 40
        if (isSubsequence(queryLower, labelLower)) return 20
        return 0
    }

    private fun isSubsequence(needle: String, haystack: String): Boolean {
        if (needle.isEmpty()) return true
        var needleIdx = 0
        for (i in haystack.indices) {
            if (haystack[i] == needle[needleIdx]) {
                needleIdx++
                if (needleIdx == needle.length) return true
            }
        }
        return false
    }
}
