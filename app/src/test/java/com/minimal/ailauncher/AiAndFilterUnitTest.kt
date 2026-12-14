package com.minimal.ailauncher

import android.provider.Settings
import com.minimal.ailauncher.ai.AiAction
import com.minimal.ailauncher.ai.LocalIntentAiProvider
import com.minimal.ailauncher.data.AppFilter
import com.minimal.ailauncher.data.AppInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiAndFilterUnitTest {

    private val sampleApps = listOf(
        AppInfo("Calendar", "com.google.android.calendar", "MainActivity", isSystemApp = false),
        AppInfo("Camera", "com.android.camera2", "CameraActivity", isSystemApp = true),
        AppInfo("Chrome", "com.android.chrome", "Main", isSystemApp = false),
        AppInfo("Spotify", "com.spotify.music", "MainActivity", isSystemApp = false),
        AppInfo("YouTube Music", "com.google.android.apps.youtube.music", "MainActivity", isSystemApp = false)
    )

    @Test
    fun appFilterRanksExactAndPrefixMatchesFirst() {
        val results = AppFilter.search(sampleApps, "cam")
        assertEquals(listOf("Camera"), results.map { it.label })

        val musicResults = AppFilter.search(sampleApps, "music")
        assertEquals(listOf("YouTube Music"), musicResults.map { it.label })

        val emptyResults = AppFilter.search(sampleApps, "")
        assertEquals(sampleApps.size, emptyResults.size)
    }

    @Test
    fun aiProviderLaunchesAppOnNaturalLanguageCommand() = runBlocking {
        val provider = LocalIntentAiProvider()
        val response = provider.respond("open spotify", sampleApps)
        assertTrue(response.action is AiAction.LaunchApp)
        assertEquals("Spotify", (response.action as AiAction.LaunchApp).app.label)
    }

    @Test
    fun aiProviderEvaluatesSimpleMath() = runBlocking {
        val provider = LocalIntentAiProvider()
        val response = provider.respond("24 * 7", sampleApps)
        assertEquals("24 * 7 = 168", response.message)
        assertEquals(AiAction.None, response.action)
    }

    @Test
    fun aiProviderRoutesSettingsIntent() = runBlocking {
        val provider = LocalIntentAiProvider()
        val response = provider.respond("wifi", sampleApps)
        assertTrue(response.action is AiAction.OpenSettings)
        assertEquals(
            Settings.ACTION_WIFI_SETTINGS,
            (response.action as AiAction.OpenSettings).settingsAction
        )
    }
}
