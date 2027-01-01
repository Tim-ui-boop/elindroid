package com.elindroid.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.elindroid.ui.screens.ElinAppScaffold
import com.elindroid.ui.theme.ElinDroidTheme

/**
 * Small Kotlin bridge so MainActivity.java can stay in Java (preserving AndroidManifest.xml and
 * check-repo.py expectations) while hosting the full Jetpack Compose UI.
 */
object ElinLauncherComposeHost {
    @JvmStatic
    fun install(
        activity: ComponentActivity,
        viewModel: ElinLauncherViewModel,
        onPickFolder: Runnable,
        onRequestStorage: Runnable,
        onPickDriver: Runnable,
        onPlay: Runnable,
    ) {
        activity.setContent {
            ElinDroidTheme {
                val state by viewModel.state.collectAsState()
                ElinAppScaffold(
                    state = state,
                    onTabSelected = viewModel::selectTab,
                    onToastShown = viewModel::clearToast,
                    onPickFolder = { onPickFolder.run() },
                    onRequestStorage = { onRequestStorage.run() },
                    onPlay = { onPlay.run() },
                    onToggleOverlay = viewModel::setOverlayVisible,
                    onPickDriver = { onPickDriver.run() },
                    onSelectResolution = viewModel::setResolutionMode,
                    onToggleLetterbox = viewModel::setLetterbox169,
                    onSelectMipmap = viewModel::setTextureMipmapLimit,
                    onSelectFps = viewModel::setFpsCap,
                    onToggleGfxDirect = viewModel::setGfxDirect,
                    onSelectDriverMode = viewModel::setVulkanDriverMode,
                    onSelectBcMode = viewModel::setBcConvertMode,
                    onToggleBepInEx = viewModel::setBepInExEnabled,
                    onToggleDiag = viewModel::setDiagLogging,
                    onConvertShaders = viewModel::convertShaders,
                    onRebuildCache = viewModel::rebuildDataCache,
                    onResetDefaults = viewModel::resetDefaults,
                )
            }
        }
    }
}
