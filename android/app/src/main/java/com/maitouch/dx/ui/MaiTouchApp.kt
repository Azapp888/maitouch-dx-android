package com.maitouch.dx.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Root composable: SongSelect ↔ Game, with the Settings screen and the Result panel shown as
 * full-screen dialogs on top (like the web modals) so the playfield session stays alive behind
 * them (Result → 继续练习 returns to the frozen playfield).
 *
 * @param windowSizeClass from `calculateWindowSizeClass(activity)`; phones (Compact) get a
 * single-column song list, tablets / landscape (Medium, Expanded) get the two-pane layout.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3WindowSizeClassApi::class)
@Composable
fun MaiTouchApp(
    viewModel: MainViewModel,
    windowSizeClass: WindowSizeClass,
) {
    val screen by viewModel.screen.collectAsStateWithLifecycle()
    val showSettings by viewModel.showSettings.collectAsStateWithLifecycle()
    val result by viewModel.result.collectAsStateWithLifecycle()
    val session by viewModel.session.collectAsStateWithLifecycle()
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val personalBests by viewModel.personalBests.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val preferredSlot by viewModel.preferredSlot.collectAsStateWithLifecycle()
    val libraryReady by viewModel.libraryReady.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(message?.id) {
        val m = message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(m.text, duration = if (m.isError) SnackbarDuration.Long else SnackbarDuration.Short)
        viewModel.consumeMessage(m.id)
    }

    BackHandler(enabled = screen == AppScreen.Game && result == null && !showSettings) {
        viewModel.exitToSongSelect()
    }

    Box(modifier = Modifier.fillMaxSize().background(MaiColors.BgBottom)) {
        when (val s = screen) {
            AppScreen.SongSelect -> {
                MaiBackdrop {
                    SongSelectScreen(
                        viewModel = viewModel,
                        songs = songs,
                        favorites = favorites,
                        personalBests = personalBests,
                        settings = settings,
                        preferredSlot = preferredSlot,
                        libraryReady = libraryReady,
                        twoPane = windowSizeClass.widthSizeClass != WindowWidthSizeClass.Compact,
                        onPlay = { song, slot, auto -> viewModel.play(song, slot, auto) },
                        onOpenSettings = { viewModel.openSettings() },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            AppScreen.Game -> {
                val activeSession = session
                if (activeSession != null) {
                    GameScreen(
                        session = activeSession,
                        active = !showSettings && result == null,
                        onExit = { viewModel.exitToSongSelect() },
                        onOpenSettings = { viewModel.openSettings() },
                        onShowResult = { viewModel.showResultNow() },
                        onCycleCenterDisplay = { viewModel.cycleCenterDisplay() },
                        onUpdateSettings = { transform -> viewModel.updateSettings(transform) },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    // Transient state while a session is being created/released.
                    LaunchedEffect(Unit) { viewModel.exitToSongSelect() }
                }
            }
        }

        // ---------------------------------------------------------------- busy overlay
        // Kept as a lightweight scrim + small floating card; fades in/out instead of popping.
        val busyLabel = busy
        AnimatedVisibility(
            visible = busyLabel != null,
            enter = fadeIn(tween(MaiMotion.Standard)),
            exit = fadeOut(tween(MaiMotion.Standard)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier.fillMaxSize().background(MaiColors.BgDeep.copy(alpha = 0.72f)),
                contentAlignment = Alignment.Center,
            ) {
                busyLabel?.let { label ->
                    GlassPanel(
                        corner = MaiRadius.lg,
                        tint = MaiColors.PanelLift.copy(alpha = 0.96f),
                        contentPadding = PaddingValues(horizontal = MaiSpace.xl, vertical = MaiSpace.lg),
                        borderColor = MaiColors.Cyan.copy(alpha = 0.28f),
                        elevation = 20.dp,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MaiSpace.md),
                        ) {
                            CircularProgressIndicator(
                                color = MaiColors.Cyan,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(label, color = MaiColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(horizontal = MaiSpace.lg, vertical = MaiSpace.md),
        ) { data ->
            Snackbar(
                snackbarData = data,
                shape = RoundedCornerShape(MaiRadius.md),
                containerColor = if (message?.isError == true) Color(0xFF3A1520) else MaiColors.PanelLift,
                contentColor = MaiColors.Text,
            )
        }
    }

    // ---------------------------------------------------------------- Result dialog
    val resultPayload = result
    if (resultPayload != null) {
        Dialog(
            onDismissRequest = { viewModel.continuePractice() },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnClickOutside = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            ResultScreen(
                payload = resultPayload,
                onRetry = { viewModel.retryFromResult() },
                onContinue = { viewModel.continuePractice() },
                onSwitchSong = { viewModel.switchSongFromResult() },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }

    // ---------------------------------------------------------------- Settings dialog
    if (showSettings) {
        Dialog(
            onDismissRequest = { viewModel.closeSettings() },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnClickOutside = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            SettingsScreen(
                settings = settings,
                busy = busy,
                onUpdate = { transform -> viewModel.updateSettings(transform) },
                onReset = { viewModel.resetSettings() },
                onFetchRemote = { url, cb -> viewModel.fetchRemoteLibrary(url, cb) },
                onReloadCatalog = { viewModel.reloadBundledCatalog() },
                onClose = { viewModel.closeSettings() },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
