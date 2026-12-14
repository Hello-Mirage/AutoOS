package com.minimal.ailauncher

import android.app.Activity
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.minimal.ailauncher.data.AppInfo
import com.minimal.ailauncher.google.GoogleAuthManager
import com.minimal.ailauncher.google.GoogleAuthOutcome
import com.minimal.ailauncher.ui.LauncherDestination
import com.minimal.ailauncher.ui.LauncherViewModel
import com.minimal.ailauncher.ui.screens.AllAppsScreen
import com.minimal.ailauncher.ui.screens.HomeScreen
import com.minimal.ailauncher.ui.screens.SettingsScreen
import com.minimal.ailauncher.ui.theme.MinimalAiLauncherTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            MinimalAiLauncherTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    LauncherRoot()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LauncherRoot(viewModel: LauncherViewModel = viewModel()) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val googleAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
        scope.launch {
            when (val outcome = GoogleAuthManager.handleAuthorizationIntentResult(context, activityResult.data)) {
                is GoogleAuthOutcome.Success ->
                    viewModel.onGoogleAuthSuccess(outcome.accessToken, outcome.email, outcome.name)
                is GoogleAuthOutcome.Error ->
                    viewModel.onGoogleAuthError(outcome.message)
                is GoogleAuthOutcome.NeedsResolution -> Unit
            }
        }
    }

    // Standard Android launcher behavior: Back returns Home from sub-screens; Back on Home does nothing.
    BackHandler(enabled = true) {
        if (uiState.destination != LauncherDestination.HOME) {
            viewModel.goHome()
        }
    }

    Crossfade(
        targetState = uiState.destination,
        animationSpec = tween(durationMillis = 140),
        label = "launcher_destination"
    ) { destination ->
        when (destination) {
            LauncherDestination.HOME -> {
                HomeScreen(
                    uiState = uiState,
                    onQueryChange = viewModel::onQueryChange,
                    onSubmitAiPrompt = viewModel::submitAiPrompt,
                    onKillAiAgent = viewModel::killAiAgent,
                    onToggleVoice = viewModel::toggleVoiceRecording,
                    onDismissAiResponse = viewModel::dismissAiResponse,
                    onLaunchApp = viewModel::launchApp,
                    onOpenAppMenu = viewModel::openAppMenu,
                    onOpenAllApps = viewModel::openAllApps,
                    onOpenSettings = viewModel::openSettings,
                    onOpenWebSearch = viewModel::openWebSearch
                )
            }

            LauncherDestination.ALL_APPS -> {
                AllAppsScreen(
                    uiState = uiState,
                    onQueryChange = viewModel::onQueryChange,
                    onLaunchApp = viewModel::launchApp,
                    onOpenAppMenu = viewModel::openAppMenu,
                    onToggleShowIcons = viewModel::toggleShowIcons,
                    onBackHome = viewModel::goHome
                )
            }

            LauncherDestination.SETTINGS -> {
                SettingsScreen(
                    uiState = uiState,
                    onSelectAiBackend = viewModel::setActiveAiBackend,
                    onSaveApiKey = viewModel::saveGeminiApiKey,
                    onSelectModel = viewModel::selectModel,
                    onTestApiKey = viewModel::testGeminiKey,
                    onRefreshModels = viewModel::refreshGeminiModels,
                    onSaveClaudeApiKey = viewModel::saveClaudeApiKey,
                    onSelectClaudeModel = viewModel::selectClaudeModel,
                    onTestClaudeKey = viewModel::testClaudeKey,
                    onRefreshClaudeModels = viewModel::refreshClaudeModels,
                    onSelectWhisperModel = viewModel::selectWhisperModel,
                    onDownloadWhisperModel = viewModel::downloadWhisperModel,
                    onDeleteWhisperModel = viewModel::deleteWhisperModel,
                    onSetPhoneHandsKilled = viewModel::setPhoneHandsKilled,
                    onConnectGoogle = {
                        val activity = context as? Activity ?: return@SettingsScreen
                        scope.launch {
                            runCatching { GoogleAuthManager.authorizeWorkspace(activity) }
                                .onSuccess { outcome ->
                                    when (outcome) {
                                        is GoogleAuthOutcome.Success ->
                                            viewModel.onGoogleAuthSuccess(
                                                outcome.accessToken,
                                                outcome.email,
                                                outcome.name
                                            )
                                        is GoogleAuthOutcome.NeedsResolution ->
                                            googleAuthLauncher.launch(
                                                IntentSenderRequest.Builder(outcome.pendingIntent).build()
                                            )
                                        is GoogleAuthOutcome.Error ->
                                            viewModel.onGoogleAuthError(outcome.message)
                                    }
                                }
                                .onFailure { err ->
                                    viewModel.onGoogleAuthError(
                                        err.localizedMessage ?: "Google Sign-In failed (check OAuth Client ID setup in Google Cloud)."
                                    )
                                }
                        }
                    },
                    onDisconnectGoogle = viewModel::disconnectGoogle,
                    onBackHome = viewModel::goHome
                )
            }
        }
    }

    uiState.selectedAppForMenu?.let { selectedApp ->
        AppActionsSheet(
            app = selectedApp,
            isPinned = selectedApp.componentKey in uiState.pinnedKeys,
            onDismiss = viewModel::dismissAppMenu,
            onTogglePin = { viewModel.togglePin(selectedApp) },
            onAppInfo = { viewModel.openAppInfo(selectedApp) },
            onUninstall = { viewModel.uninstallApp(selectedApp) }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppActionsSheet(
    app: AppInfo,
    isPinned: Boolean,
    onDismiss: () -> Unit,
    onTogglePin: () -> Unit,
    onAppInfo: () -> Unit,
    onUninstall: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 8.dp)
        ) {
            Text(
                text = app.label,
                style = MaterialTheme.typography.headlineMedium
            )
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(16.dp))

            SheetActionRow(
                icon = Icons.Rounded.PushPin,
                label = if (isPinned) "Unpin from Home" else "Pin to Home",
                onClick = onTogglePin
            )
            SheetActionRow(
                icon = Icons.Rounded.Info,
                label = "App info",
                onClick = onAppInfo
            )
            if (!app.isSystemApp) {
                SheetActionRow(
                    icon = Icons.Rounded.DeleteOutline,
                    label = "Uninstall",
                    onClick = onUninstall
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge
        )
    }
}
