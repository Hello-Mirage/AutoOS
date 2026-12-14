package com.minimal.ailauncher.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.minimal.ailauncher.ai.AiAction
import com.minimal.ailauncher.ai.AiProvider
import com.minimal.ailauncher.ai.AiResponse
import com.minimal.ailauncher.ai.ClaudeAiProvider
import com.minimal.ailauncher.ai.ClaudeModelOption
import com.minimal.ailauncher.ai.GeminiAiProvider
import com.minimal.ailauncher.ai.GeminiModelOption
import com.minimal.ailauncher.data.AppFilter
import com.minimal.ailauncher.data.AppInfo
import com.minimal.ailauncher.data.InstalledAppsRepository
import com.minimal.ailauncher.data.PreferencesRepository
import com.minimal.ailauncher.voice.AudioCapture
import com.minimal.ailauncher.voice.WhisperEngine
import com.minimal.ailauncher.voice.WhisperModelManager
import com.minimal.ailauncher.agent.PhoneControlAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class LauncherDestination {
    HOME,
    ALL_APPS,
    SETTINGS
}

@Immutable
sealed interface DrawerItem {
    val key: String

    @Immutable
    data class Header(val letter: Char) : DrawerItem {
        override val key: String = "header_$letter"
    }

    @Immutable
    data class App(val info: AppInfo) : DrawerItem {
        override val key: String = info.componentKey
    }
}

@Immutable
data class LauncherUiState(
    val destination: LauncherDestination = LauncherDestination.HOME,
    val allApps: List<AppInfo> = emptyList(),
    val filteredApps: List<AppInfo> = emptyList(),
    val drawerItems: List<DrawerItem> = emptyList(),
    val sectionIndexMap: Map<Char, Int> = emptyMap(),
    val availableLetters: List<Char> = emptyList(),
    val pinnedApps: List<AppInfo> = emptyList(),
    val pinnedKeys: Set<String> = emptySet(),
    val query: String = "",
    val showAppIcons: Boolean = false,
    val aiResponse: AiResponse? = null,
    val isAiThinking: Boolean = false,
    val selectedAppForMenu: AppInfo? = null,
    val geminiApiKey: String = "",
    val selectedModel: String = PreferencesRepository.DEFAULT_GEMINI_MODEL,
    val availableModels: List<GeminiModelOption> = GeminiAiProvider.RECOMMENDED_MODELS,
    val aiTestStatus: String? = null,
    val googleUserEmail: String? = null,
    val googleUserName: String? = null,
    val isGoogleConnected: Boolean = false,
    val googleAuthStatus: String? = null,
    val whisperModelId: String = PreferencesRepository.DEFAULT_WHISPER_MODEL,
    val isWhisperDownloaded: Boolean = false,
    val whisperDownloadProgress: Float? = null,
    val whisperStatus: String? = null,
    val isRecording: Boolean = false,
    val isTranscribing: Boolean = false,
    val phoneHandsKilled: Boolean = false,
    val activeAiBackend: String = PreferencesRepository.BACKEND_GEMINI,
    val claudeApiKey: String = "",
    val selectedClaudeModel: String = PreferencesRepository.DEFAULT_CLAUDE_MODEL,
    val availableClaudeModels: List<ClaudeModelOption> = ClaudeAiProvider.RECOMMENDED_MODELS,
    val claudeTestStatus: String? = null
)

class LauncherViewModel(application: Application) : AndroidViewModel(application) {

    private val appsRepository = InstalledAppsRepository(application)
    private val preferencesRepository = PreferencesRepository(application)
    private val audioCapture = AudioCapture()
    private val whisperEngine = WhisperEngine()

    private lateinit var claudeProvider: ClaudeAiProvider
    private val geminiProvider = GeminiAiProvider(
        apiKeyProvider = { preferencesRepository.geminiApiKey.value },
        modelProvider = { preferencesRepository.selectedModel.value },
        googleTokenProvider = { preferencesRepository.googleAccessToken.value },
        launchAppNow = { app -> appsRepository.launchApp(app) },
        askClaudeDelegate = { prompt -> claudeProvider.simplePrompt(prompt) }
    )
    init {
        claudeProvider = ClaudeAiProvider(
            apiKeyProvider = { preferencesRepository.claudeApiKey.value },
            modelProvider = { preferencesRepository.selectedClaudeModel.value },
            googleTokenProvider = { preferencesRepository.googleAccessToken.value },
            launchAppNow = { app -> appsRepository.launchApp(app) },
            askGeminiDelegate = { prompt -> geminiProvider.simplePrompt(prompt) }
        )
    }
    private var activeAgentJob: Job? = null

    private val destination = MutableStateFlow(LauncherDestination.HOME)
    private val query = MutableStateFlow("")
    private val aiResponse = MutableStateFlow<AiResponse?>(null)
    private val isAiThinking = MutableStateFlow(false)
    private val selectedAppForMenu = MutableStateFlow<AppInfo?>(null)
    private val availableModels = MutableStateFlow(GeminiAiProvider.RECOMMENDED_MODELS)
    private val aiTestStatus = MutableStateFlow<String?>(null)
    private val availableClaudeModels = MutableStateFlow(ClaudeAiProvider.RECOMMENDED_MODELS)
    private val claudeTestStatus = MutableStateFlow<String?>(null)
    private val googleAuthStatus = MutableStateFlow<String?>(null)
    private val whisperDownloadProgress = MutableStateFlow<Float?>(null)
    private val whisperStatus = MutableStateFlow<String?>(null)
    private val whisperRefreshTick = MutableStateFlow(0)
    private val isRecording = MutableStateFlow(false)
    private val isTranscribing = MutableStateFlow(false)

    private data class NavigationState(
        val destination: LauncherDestination,
        val query: String,
        val aiResponse: AiResponse?,
        val isAiThinking: Boolean,
        val selectedApp: AppInfo?
    )

    private data class SettingsState(
        val apiKey: String,
        val model: String,
        val models: List<GeminiModelOption>,
        val aiTestStatus: String?,
        val googleToken: String?,
        val googleEmail: String?,
        val googleName: String?,
        val googleAuthStatus: String?
    )

    private data class VoiceState(
        val whisperModelId: String,
        val isDownloaded: Boolean,
        val downloadProgress: Float?,
        val status: String?,
        val isRecording: Boolean,
        val isTranscribing: Boolean,
        val phoneHandsKilled: Boolean
    )

    private val navigationState = combine(
        destination,
        query,
        aiResponse,
        isAiThinking,
        selectedAppForMenu
    ) { dest, q, ai, thinking, selected ->
        NavigationState(dest, q, ai, thinking, selected)
    }

    private val settingsState = combine(
        preferencesRepository.geminiApiKey,
        preferencesRepository.selectedModel,
        availableModels,
        aiTestStatus,
        combine(
            preferencesRepository.googleAccessToken,
            preferencesRepository.googleUserEmail,
            preferencesRepository.googleUserName,
            googleAuthStatus
        ) { token, email, name, authStatus ->
            listOf(token, email, name, authStatus)
        }
    ) { apiKey, model, models, testStatus, googleList ->
        SettingsState(
            apiKey = apiKey,
            model = model,
            models = models,
            aiTestStatus = testStatus,
            googleToken = googleList[0],
            googleEmail = googleList[1],
            googleName = googleList[2],
            googleAuthStatus = googleList[3]
        )
    }

    private data class ClaudeSettingsState(
        val backend: String,
        val apiKey: String,
        val model: String,
        val models: List<ClaudeModelOption>,
        val testStatus: String?
    )

    private val claudeSettingsState = combine(
        preferencesRepository.activeAiBackend,
        preferencesRepository.claudeApiKey,
        preferencesRepository.selectedClaudeModel,
        availableClaudeModels,
        claudeTestStatus
    ) { backend, key, model, models, status ->
        ClaudeSettingsState(backend, key, model, models, status)
    }

    private val voiceState = combine(
        preferencesRepository.whisperModelId,
        whisperRefreshTick,
        whisperDownloadProgress,
        whisperStatus,
        combine(
            isRecording,
            isTranscribing,
            preferencesRepository.phoneHandsKilled
        ) { rec, trans, killed -> Triple(rec, trans, killed) }
    ) { modelId, _, progress, status, (rec, trans, killed) ->
        VoiceState(
            whisperModelId = modelId,
            isDownloaded = WhisperModelManager.isModelDownloaded(getApplication(), modelId),
            downloadProgress = progress,
            status = status,
            isRecording = rec,
            isTranscribing = trans,
            phoneHandsKilled = killed
        )
    }

    val uiState: StateFlow<LauncherUiState> = combine(
        appsRepository.apps,
        preferencesRepository.pinnedKeys,
        preferencesRepository.showAppIcons,
        navigationState,
        settingsState,
        voiceState,
        claudeSettingsState
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val apps = values[0] as List<AppInfo>
        @Suppress("UNCHECKED_CAST")
        val pinnedKeys = values[1] as Set<String>
        val showIcons = values[2] as Boolean
        val nav = values[3] as NavigationState
        val settings = values[4] as SettingsState
        val voice = values[5] as VoiceState
        val claude = values[6] as ClaudeSettingsState

        val pinned = if (pinnedKeys.isEmpty()) {
            apps.take(5)
        } else {
            apps.filter { it.componentKey in pinnedKeys }
        }

        val filtered = AppFilter.search(apps, nav.query)
        val (drawerItems, sectionMap) = buildDrawerItems(filtered, nav.query)

        LauncherUiState(
            destination = nav.destination,
            allApps = apps,
            filteredApps = filtered,
            drawerItems = drawerItems,
            sectionIndexMap = sectionMap,
            availableLetters = sectionMap.keys.toList(),
            pinnedApps = pinned,
            pinnedKeys = pinnedKeys,
            query = nav.query,
            showAppIcons = showIcons,
            aiResponse = nav.aiResponse,
            isAiThinking = nav.isAiThinking,
            selectedAppForMenu = nav.selectedApp,
            geminiApiKey = settings.apiKey,
            selectedModel = settings.model,
            availableModels = settings.models,
            aiTestStatus = settings.aiTestStatus,
            googleUserEmail = settings.googleEmail,
            googleUserName = settings.googleName,
            isGoogleConnected = !settings.googleToken.isNullOrBlank(),
            googleAuthStatus = settings.googleAuthStatus,
            whisperModelId = voice.whisperModelId,
            isWhisperDownloaded = voice.isDownloaded,
            whisperDownloadProgress = voice.downloadProgress,
            whisperStatus = voice.status,
            isRecording = voice.isRecording,
            isTranscribing = voice.isTranscribing,
            phoneHandsKilled = voice.phoneHandsKilled,
            activeAiBackend = claude.backend,
            claudeApiKey = claude.apiKey,
            selectedClaudeModel = claude.model,
            availableClaudeModels = claude.models,
            claudeTestStatus = claude.testStatus
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = LauncherUiState()
        )

    init {
        PhoneControlAccessibilityService.isKilled = preferencesRepository.phoneHandsKilled.value
        appsRepository.startObserving()
    }

    override fun onCleared() {
        appsRepository.stopObserving()
        if (isRecording.value) {
            audioCapture.stopAndGetSamples()
        }
        viewModelScope.launch { whisperEngine.release() }
        super.onCleared()
    }

    fun openAllApps() {
        destination.value = LauncherDestination.ALL_APPS
        aiResponse.value = null
    }

    fun openSettings() {
        destination.value = LauncherDestination.SETTINGS
        aiResponse.value = null
    }

    fun goHome() {
        destination.value = LauncherDestination.HOME
        query.value = ""
        aiResponse.value = null
    }

    fun onQueryChange(newQuery: String) {
        query.value = newQuery
        if (newQuery.isEmpty()) {
            aiResponse.value = null
        }
    }

    fun submitAiPrompt() {
        val currentQuery = query.value.trim()
        if (currentQuery.isEmpty() || isAiThinking.value) return

        activeAgentJob?.cancel()
        activeAgentJob = viewModelScope.launch {
            isAiThinking.value = true
            val activeProvider: AiProvider = if (
                preferencesRepository.activeAiBackend.value == PreferencesRepository.BACKEND_CLAUDE &&
                preferencesRepository.claudeApiKey.value.isNotBlank()
            ) {
                claudeProvider
            } else {
                geminiProvider
            }
            val response = activeProvider.respond(currentQuery, uiState.value.allApps)
            isAiThinking.value = false
            aiResponse.value = response
            query.value = ""

            when (val action = response.action) {
                is AiAction.LaunchApp -> {
                    appsRepository.launchApp(action.app)
                }
                is AiAction.OpenAllApps -> {
                    destination.value = LauncherDestination.ALL_APPS
                }
                is AiAction.OpenSettings -> {
                    openSettingsScreen(action.settingsAction)
                }
                is AiAction.DialNumber -> {
                    openDialer(action.phoneNumber)
                }
                is AiAction.WebSearch -> Unit
                AiAction.None -> Unit
            }
        }
    }

    fun killAiAgent() {
        activeAgentJob?.cancel()
        activeAgentJob = null
        isAiThinking.value = false
        setPhoneHandsKilled(true)
        aiResponse.value = AiResponse(
            message = "Kill Switch activated — AI hands paused and current task stopped."
        )
    }

    fun setPhoneHandsKilled(killed: Boolean) {
        PhoneControlAccessibilityService.isKilled = killed
        preferencesRepository.setPhoneHandsKilled(killed)
    }

    fun toggleVoiceRecording() {
        if (isTranscribing.value) return

        val modelId = preferencesRepository.whisperModelId.value
        val modelFile = WhisperModelManager.getModelFile(getApplication(), modelId)
        if (!WhisperModelManager.isModelDownloaded(getApplication(), modelId)) {
            aiResponse.value = AiResponse(
                message = "On-device Whisper model not downloaded yet. Open Settings (gear icon) -> On-Device Whisper to download (~32 MB)."
            )
            return
        }

        if (!isRecording.value) {
            val started = audioCapture.start(viewModelScope)
            if (started) {
                isRecording.value = true
                aiResponse.value = null
            } else {
                aiResponse.value = AiResponse(message = "Could not start microphone recording.")
            }
        } else {
            isRecording.value = false
            val samples = audioCapture.stopAndGetSamples()
            if (samples.isEmpty()) return

            viewModelScope.launch {
                isTranscribing.value = true
                val transcript = whisperEngine.transcribe(modelFile, samples)
                isTranscribing.value = false
                if (transcript.isNotBlank()) {
                    query.value = transcript
                    submitAiPrompt()
                } else {
                    aiResponse.value = AiResponse(message = "Could not hear speech. Try speaking closer to the mic.")
                }
            }
        }
    }

    fun selectWhisperModel(modelId: String) {
        preferencesRepository.setWhisperModelId(modelId)
        whisperRefreshTick.value++
    }

    fun downloadWhisperModel() {
        if (whisperDownloadProgress.value != null) return
        val modelId = preferencesRepository.whisperModelId.value
        viewModelScope.launch {
            whisperDownloadProgress.value = 0f
            whisperStatus.value = "Downloading $modelId…"
            val res = WhisperModelManager.downloadModel(getApplication(), modelId) { progress ->
                whisperDownloadProgress.value = progress
            }
            whisperDownloadProgress.value = null
            whisperRefreshTick.value++
            whisperStatus.value = res.fold(
                onSuccess = { "Model ready for offline voice." },
                onFailure = { err -> "Download failed: ${err.localizedMessage}" }
            )
        }
    }

    fun deleteWhisperModel() {
        val modelId = preferencesRepository.whisperModelId.value
        WhisperModelManager.deleteModel(getApplication(), modelId)
        whisperRefreshTick.value++
        whisperStatus.value = "Deleted local model."
        viewModelScope.launch { whisperEngine.release() }
    }

    fun dismissAiResponse() {
        aiResponse.value = null
        geminiProvider.clearHistory()
        claudeProvider.clearHistory()
    }

    fun launchApp(app: AppInfo) {
        appsRepository.launchApp(app)
        query.value = ""
        aiResponse.value = null
        destination.value = LauncherDestination.HOME
    }

    fun openAppMenu(app: AppInfo) {
        selectedAppForMenu.value = app
    }

    fun dismissAppMenu() {
        selectedAppForMenu.value = null
    }

    fun togglePin(app: AppInfo) {
        preferencesRepository.togglePin(app.componentKey)
        selectedAppForMenu.value = null
    }

    fun toggleShowIcons() {
        preferencesRepository.setShowAppIcons(!uiState.value.showAppIcons)
    }

    fun openAppInfo(app: AppInfo) {
        selectedAppForMenu.value = null
        appsRepository.openAppInfo(app)
    }

    fun uninstallApp(app: AppInfo) {
        selectedAppForMenu.value = null
        appsRepository.uninstallApp(app)
    }

    fun saveGeminiApiKey(key: String) {
        preferencesRepository.setGeminiApiKey(key)
        aiTestStatus.value = if (key.isBlank()) "API key cleared." else "API key saved."
    }

    fun selectModel(modelId: String) {
        preferencesRepository.setSelectedModel(modelId)
    }

    fun testGeminiKey(key: String, model: String) {
        if (key.isBlank()) {
            aiTestStatus.value = "Enter your Google AI Studio API key first."
            return
        }
        viewModelScope.launch {
            aiTestStatus.value = "Testing $model…"
            val res = GeminiAiProvider.testApiKey(key, model)
            aiTestStatus.value = res.fold(
                onSuccess = { msg ->
                    preferencesRepository.setGeminiApiKey(key)
                    preferencesRepository.setSelectedModel(model)
                    msg
                },
                onFailure = { err -> "Failed: ${err.localizedMessage}" }
            )
        }
    }

    fun refreshGeminiModels(key: String) {
        if (key.isBlank()) {
            aiTestStatus.value = "Enter your API key first to fetch models."
            return
        }
        viewModelScope.launch {
            aiTestStatus.value = "Fetching models from Google AI Studio…"
            val res = GeminiAiProvider.fetchAvailableModels(key)
            res.onSuccess { list ->
                availableModels.value = list
                aiTestStatus.value = "Loaded ${list.size} Gemini models."
            }.onFailure { err ->
                aiTestStatus.value = "Could not fetch models: ${err.localizedMessage}"
            }
        }
    }

    fun setActiveAiBackend(backend: String) {
        preferencesRepository.setActiveAiBackend(backend)
    }

    fun saveClaudeApiKey(key: String) {
        preferencesRepository.setClaudeApiKey(key)
        claudeTestStatus.value = if (key.isBlank()) "Claude API key cleared." else "Claude API key saved."
        if (key.isNotBlank()) {
            preferencesRepository.setActiveAiBackend(PreferencesRepository.BACKEND_CLAUDE)
        }
    }

    fun selectClaudeModel(modelId: String) {
        preferencesRepository.setSelectedClaudeModel(modelId)
    }

    fun testClaudeKey(key: String, model: String) {
        if (key.isBlank()) {
            claudeTestStatus.value = "Enter your Anthropic API key first."
            return
        }
        viewModelScope.launch {
            claudeTestStatus.value = "Testing $model…"
            val res = ClaudeAiProvider.testApiKey(key, model)
            claudeTestStatus.value = res.fold(
                onSuccess = { msg ->
                    preferencesRepository.setClaudeApiKey(key)
                    preferencesRepository.setSelectedClaudeModel(model)
                    msg
                },
                onFailure = { err -> "Failed: ${err.localizedMessage}" }
            )
        }
    }

    fun refreshClaudeModels(key: String) {
        if (key.isBlank()) {
            claudeTestStatus.value = "Enter your Anthropic API key first."
            return
        }
        viewModelScope.launch {
            claudeTestStatus.value = "Fetching models from Anthropic…"
            val res = ClaudeAiProvider.fetchAvailableModels(key)
            res.onSuccess { list ->
                availableClaudeModels.value = list
                claudeTestStatus.value = "Loaded ${list.size} Claude models."
            }.onFailure { err ->
                claudeTestStatus.value = "Could not fetch models: ${err.localizedMessage}"
            }
        }
    }

    fun onGoogleAuthSuccess(accessToken: String, email: String?, name: String?) {
        preferencesRepository.setGoogleSession(accessToken, email, name)
        googleAuthStatus.value = "Connected Google Workspace (${email ?: "signed in"})."
    }

    fun onGoogleAuthError(message: String) {
        googleAuthStatus.value = message
    }

    fun disconnectGoogle() {
        preferencesRepository.clearGoogleSession()
        googleAuthStatus.value = "Disconnected Google account."
    }

    fun openWebSearch(searchQuery: String) {
        val uri = Uri.parse("https://www.google.com/search?q=${Uri.encode(searchQuery)}")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { getApplication<Application>().startActivity(intent) }
    }

    private fun openDialer(phoneNumber: String) {
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(phoneNumber)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { getApplication<Application>().startActivity(intent) }
    }

    private fun openSettingsScreen(settingsAction: String) {
        val intent = Intent(settingsAction).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { getApplication<Application>().startActivity(intent) }
    }

    private fun buildDrawerItems(
        apps: List<AppInfo>,
        query: String
    ): Pair<List<DrawerItem>, Map<Char, Int>> {
        if (query.isNotBlank()) {
            return apps.map { DrawerItem.App(it) } to emptyMap()
        }
        val itemsList = ArrayList<DrawerItem>(apps.size + 26)
        val indexMap = LinkedHashMap<Char, Int>(26)
        var lastLetter: Char? = null
        for (app in apps) {
            val letter = app.sectionLetter
            if (letter != lastLetter) {
                indexMap[letter] = itemsList.size
                itemsList.add(DrawerItem.Header(letter))
                lastLetter = letter
            }
            itemsList.add(DrawerItem.App(app))
        }
        return itemsList to indexMap
    }
}
