package com.minimal.ailauncher.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lightweight local persistence for pinned home apps, AI BYOK settings, and Google connection state.
 */
class PreferencesRepository(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _pinnedKeys = MutableStateFlow(loadPinnedKeys())
    val pinnedKeys: StateFlow<Set<String>> = _pinnedKeys.asStateFlow()

    private val _showAppIcons = MutableStateFlow(prefs.getBoolean(KEY_SHOW_ICONS, false))
    val showAppIcons: StateFlow<Boolean> = _showAppIcons.asStateFlow()

    private val _geminiApiKey = MutableStateFlow(prefs.getString(KEY_GEMINI_API_KEY, "") ?: "")
    val geminiApiKey: StateFlow<String> = _geminiApiKey.asStateFlow()

    private val _selectedModel = MutableStateFlow(
        prefs.getString(KEY_SELECTED_MODEL, DEFAULT_GEMINI_MODEL) ?: DEFAULT_GEMINI_MODEL
    )
    val selectedModel: StateFlow<String> = _selectedModel.asStateFlow()

    private val _googleAccessToken = MutableStateFlow(prefs.getString(KEY_GOOGLE_TOKEN, null))
    val googleAccessToken: StateFlow<String?> = _googleAccessToken.asStateFlow()

    private val _googleUserEmail = MutableStateFlow(prefs.getString(KEY_GOOGLE_EMAIL, null))
    val googleUserEmail: StateFlow<String?> = _googleUserEmail.asStateFlow()

    private val _googleUserName = MutableStateFlow(prefs.getString(KEY_GOOGLE_NAME, null))
    val googleUserName: StateFlow<String?> = _googleUserName.asStateFlow()

    private val _whisperModelId = MutableStateFlow(
        prefs.getString(KEY_WHISPER_MODEL, DEFAULT_WHISPER_MODEL) ?: DEFAULT_WHISPER_MODEL
    )
    val whisperModelId: StateFlow<String> = _whisperModelId.asStateFlow()

    private val _phoneHandsKilled = MutableStateFlow(prefs.getBoolean(KEY_PHONE_HANDS_KILLED, false))
    val phoneHandsKilled: StateFlow<Boolean> = _phoneHandsKilled.asStateFlow()

    private val _activeAiBackend = MutableStateFlow(
        prefs.getString(KEY_ACTIVE_AI_BACKEND, BACKEND_GEMINI) ?: BACKEND_GEMINI
    )
    val activeAiBackend: StateFlow<String> = _activeAiBackend.asStateFlow()

    private val _claudeApiKey = MutableStateFlow(prefs.getString(KEY_CLAUDE_API_KEY, "") ?: "")
    val claudeApiKey: StateFlow<String> = _claudeApiKey.asStateFlow()

    private val _selectedClaudeModel = MutableStateFlow(
        prefs.getString(KEY_SELECTED_CLAUDE_MODEL, DEFAULT_CLAUDE_MODEL) ?: DEFAULT_CLAUDE_MODEL
    )
    val selectedClaudeModel: StateFlow<String> = _selectedClaudeModel.asStateFlow()

    private fun loadPinnedKeys(): Set<String> {
        return prefs.getStringSet(KEY_PINNED_APPS, emptySet())?.toSet() ?: emptySet()
    }

    fun togglePin(componentKey: String) {
        val updated = _pinnedKeys.value.toMutableSet()
        if (!updated.add(componentKey)) {
            updated.remove(componentKey)
        }
        prefs.edit().putStringSet(KEY_PINNED_APPS, updated).apply()
        _pinnedKeys.value = updated
    }

    fun setShowAppIcons(show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_ICONS, show).apply()
        _showAppIcons.value = show
    }

    fun setGeminiApiKey(apiKey: String) {
        val cleaned = apiKey.trim()
        prefs.edit().putString(KEY_GEMINI_API_KEY, cleaned).apply()
        _geminiApiKey.value = cleaned
    }

    fun setSelectedModel(modelId: String) {
        val cleaned = modelId.trim().ifEmpty { DEFAULT_GEMINI_MODEL }
        prefs.edit().putString(KEY_SELECTED_MODEL, cleaned).apply()
        _selectedModel.value = cleaned
    }

    fun setGoogleSession(token: String?, email: String?, name: String?) {
        prefs.edit()
            .putString(KEY_GOOGLE_TOKEN, token)
            .putString(KEY_GOOGLE_EMAIL, email)
            .putString(KEY_GOOGLE_NAME, name)
            .apply()
        _googleAccessToken.value = token
        _googleUserEmail.value = email
        _googleUserName.value = name
    }

    fun clearGoogleSession() {
        setGoogleSession(token = null, email = null, name = null)
    }

    fun setWhisperModelId(modelId: String) {
        prefs.edit().putString(KEY_WHISPER_MODEL, modelId).apply()
        _whisperModelId.value = modelId
    }

    fun setPhoneHandsKilled(killed: Boolean) {
        prefs.edit().putBoolean(KEY_PHONE_HANDS_KILLED, killed).apply()
        _phoneHandsKilled.value = killed
    }

    fun setActiveAiBackend(backend: String) {
        prefs.edit().putString(KEY_ACTIVE_AI_BACKEND, backend).apply()
        _activeAiBackend.value = backend
    }

    fun setClaudeApiKey(apiKey: String) {
        val cleaned = apiKey.trim()
        prefs.edit().putString(KEY_CLAUDE_API_KEY, cleaned).apply()
        _claudeApiKey.value = cleaned
    }

    fun setSelectedClaudeModel(modelId: String) {
        val cleaned = modelId.trim().ifEmpty { DEFAULT_CLAUDE_MODEL }
        prefs.edit().putString(KEY_SELECTED_CLAUDE_MODEL, cleaned).apply()
        _selectedClaudeModel.value = cleaned
    }

    companion object {
        private const val PREFS_NAME = "minimal_ai_launcher_prefs"
        private const val KEY_PINNED_APPS = "pinned_apps"
        private const val KEY_SHOW_ICONS = "show_app_icons"
        private const val KEY_GEMINI_API_KEY = "gemini_api_key"
        private const val KEY_SELECTED_MODEL = "selected_gemini_model"
        private const val KEY_GOOGLE_TOKEN = "google_access_token"
        private const val KEY_GOOGLE_EMAIL = "google_user_email"
        private const val KEY_GOOGLE_NAME = "google_user_name"
        private const val KEY_WHISPER_MODEL = "whisper_model_id"
        private const val KEY_PHONE_HANDS_KILLED = "phone_hands_killed"
        private const val KEY_ACTIVE_AI_BACKEND = "active_ai_backend"
        private const val KEY_CLAUDE_API_KEY = "claude_api_key"
        private const val KEY_SELECTED_CLAUDE_MODEL = "selected_claude_model"

        const val BACKEND_GEMINI = "GEMINI"
        const val BACKEND_CLAUDE = "CLAUDE"
        const val DEFAULT_GEMINI_MODEL = "gemini-3.5-flash"
        const val DEFAULT_CLAUDE_MODEL = "claude-sonnet-5-5"
        const val DEFAULT_WHISPER_MODEL = "tiny.en-q5_1"
    }
}
