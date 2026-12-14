package com.minimal.ailauncher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.minimal.ailauncher.data.AppInfo
import com.minimal.ailauncher.ui.DrawerItem
import com.minimal.ailauncher.ui.LauncherUiState
import com.minimal.ailauncher.ui.components.AppRow
import kotlinx.coroutines.launch

@Composable
fun AllAppsScreen(
    uiState: LauncherUiState,
    onQueryChange: (String) -> Unit,
    onLaunchApp: (AppInfo) -> Unit,
    onOpenAppMenu: (AppInfo) -> Unit,
    onToggleShowIcons: () -> Unit,
    onBackHome: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current

    val drawerItems = uiState.drawerItems
    val sectionIndexMap = uiState.sectionIndexMap
    val availableLetters = uiState.availableLetters

    var activeScrubLetter by remember { mutableStateOf<Char?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        // Top Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBackHome) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back to Home"
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Column {
                    Text(
                        text = "All Apps",
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Text(
                        text = "${uiState.filteredApps.size} installed",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            IconButton(onClick = onToggleShowIcons) {
                Icon(
                    imageVector = if (uiState.showAppIcons) {
                        Icons.Rounded.Visibility
                    } else {
                        Icons.Rounded.VisibilityOff
                    },
                    contentDescription = if (uiState.showAppIcons) "Hide icons" else "Show icons",
                    tint = MaterialTheme.colorScheme.secondary
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Instant Search Field
        OutlinedTextField(
            value = uiState.query,
            onValueChange = onQueryChange,
            placeholder = {
                Text(
                    text = "Filter all apps…",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(20.dp)
                )
            },
            trailingIcon = {
                if (uiState.query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Clear",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                focusedBorderColor = MaterialTheme.colorScheme.outline,
                unfocusedBorderColor = MaterialTheme.colorScheme.outline
            ),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Alphabetical App List + Finger-Scrollable A-Z Index Rail
        Box(modifier = Modifier.weight(1f)) {
            if (drawerItems.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No apps match \"${uiState.query}\"",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(end = if (availableLetters.isNotEmpty()) 32.dp else 0.dp)
                ) {
                    items(
                        items = drawerItems,
                        key = { it.key },
                        contentType = { item ->
                            when (item) {
                                is DrawerItem.Header -> "header"
                                is DrawerItem.App -> "app"
                            }
                        }
                    ) { item ->
                        when (item) {
                            is DrawerItem.Header -> {
                                Text(
                                    text = item.letter.toString(),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.padding(
                                        start = 12.dp,
                                        top = 14.dp,
                                        bottom = 4.dp
                                    )
                                )
                            }

                            is DrawerItem.App -> {
                                AppRow(
                                    app = item.info,
                                    showIcon = uiState.showAppIcons,
                                    isPinnedBadge = item.info.componentKey in uiState.pinnedKeys,
                                    onClick = { onLaunchApp(item.info) },
                                    onLongClick = { onOpenAppMenu(item.info) }
                                )
                            }
                        }
                    }
                }

                // Right-side A-Z Index Rail (tap or slide finger up/down to scrub)
                if (availableLetters.isNotEmpty()) {
                    var railHeightPx by remember { mutableIntStateOf(0) }

                    Column(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .width(32.dp)
                            .padding(vertical = 8.dp)
                            .onSizeChanged { railHeightPx = it.height }
                            .pointerInput(availableLetters, sectionIndexMap) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    down.consume()

                                    fun jumpToY(y: Float) {
                                        if (railHeightPx <= 0 || availableLetters.isEmpty()) return
                                        val fraction = (y / railHeightPx.toFloat()).coerceIn(0f, 0.9999f)
                                        val letterIdx = (fraction * availableLetters.size)
                                            .toInt()
                                            .coerceIn(0, availableLetters.lastIndex)
                                        val letter = availableLetters[letterIdx]
                                        if (letter != activeScrubLetter) {
                                            activeScrubLetter = letter
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            val targetIdx = sectionIndexMap[letter] ?: return
                                            coroutineScope.launch {
                                                listState.scrollToItem(targetIdx)
                                            }
                                        }
                                    }

                                    jumpToY(down.position.y)

                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull() ?: break
                                        if (!change.pressed) {
                                            change.consume()
                                            break
                                        }
                                        change.consume()
                                        jumpToY(change.position.y)
                                    }

                                    activeScrubLetter = null
                                }
                            },
                        verticalArrangement = Arrangement.SpaceEvenly,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        availableLetters.forEach { letter ->
                            val isActive = letter == activeScrubLetter
                            Text(
                                text = letter.toString(),
                                fontSize = if (isActive) 13.sp else 11.sp,
                                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                                color = if (isActive) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.secondary
                                }
                            )
                        }
                    }
                }

                // Floating Letter Indicator while sliding finger on A-Z rail
                activeScrubLetter?.let { letter ->
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        tonalElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 48.dp)
                            .size(56.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = letter.toString(),
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}
