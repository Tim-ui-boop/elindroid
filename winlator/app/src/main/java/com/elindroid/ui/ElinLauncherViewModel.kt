package com.elindroid.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.elindroid.nativeunity.NativeShaderConverter
import com.elindroid.runtime.DriverManager
import com.elindroid.runtime.ElinRuntime
import com.elindroid.runtime.NativeLaunch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream

enum class LauncherTab { PLAY, SETTINGS }

enum class ReadinessTone { READY, PREPARING, SETUP, PC_SHADERS }

data class LauncherUiState(
    val currentTab: LauncherTab = LauncherTab.PLAY,
    val hasStoragePermission: Boolean = false,
    val gamePath: String? = null,
    val gameFolderName: String? = null,
    val gameVersion: String? = null,
    val hasVulkanShaders: Boolean = false,
    val nativeSupported: Boolean = false,
    val hasWineRuntime: Boolean = false,
    val dataCacheMb: Long = 0L,
    val hasImportedDriver: Boolean = false,
    val driverLabel: String = "none",
    val hasBepInExPreloader: Boolean = false,
    val bepInExPreloaderName: String? = null,
    val hasBepInExFolder: Boolean = false,
    val isBusy: Boolean = false,
    val statusText: String = "",
    val errorText: String? = null,
    val toastText: String? = null,
    // Native engine settings (synced with SharedPreferences read by NativeLaunch.java)
    val resolutionMode: String = "balanced",     // "720p", "balanced", "native"
    val letterbox169: Boolean = false,
    val textureMipmapLimit: Int = 0,             // 0, 1, 2
    val fpsCap: Int = 60,                        // 30, 45, 60, 120
    val useSwappy: Boolean = true,               // UNWIRED: swappy_switch.cpp not built in unity-native
    val gfxDirect: Boolean = false,
    val vulkanDriverMode: String = "system",     // "system", "custom"
    val bcConvertMode: String = "auto",          // "auto", "on", "off"
    val overlayVisible: Boolean = true,
    val bepInExEnabled: Boolean = false,         // Experimental / partial wiring
    val diagLogging: Boolean = false,
    // Legacy Wine-only settings (displayed read-only / warned, never silently applied to Native)
    val wineGfxDirect: Boolean = false,
    val wineGameNativeAudio: Boolean = true,
    val wineDxvkSarek: Boolean = false,
    val wineTuDebugSafe: Boolean = true,
    val wineAudioDebug: Boolean = true,
    val wineResolutionMode: String = "auto",
) {
    val readinessTone: ReadinessTone
        get() = when {
            isBusy -> ReadinessTone.PREPARING
            !hasStoragePermission || gamePath == null || !nativeSupported -> ReadinessTone.SETUP
            !hasVulkanShaders -> ReadinessTone.PC_SHADERS
            else -> ReadinessTone.READY
        }

    val readinessLabel: String
        get() = when (readinessTone) {
            ReadinessTone.READY -> "Ready"
            ReadinessTone.PREPARING -> "Preparing"
            ReadinessTone.SETUP -> "Setup needed"
            ReadinessTone.PC_SHADERS -> "Needs Vulkan shaders"
        }

    val resolutionShortPill: String
        get() = when (resolutionMode) {
            "720p" -> "720p"
            "native" -> "Native"
            else -> "1600w"
        }

    val fpsShortPill: String
        get() = if (fpsCap >= 120) "Unlimited" else "$fpsCap fps"

    val driverShortPill: String
        get() = if (vulkanDriverMode == "custom" && hasImportedDriver) {
            val clean = driverLabel.substringBefore(" (").trim()
            if (clean.isNotEmpty() && clean != "imported") "Turnip $clean" else "Custom driver"
        } else {
            "System Adreno"
        }

    val displayFolderPath: String
        get() {
            val p = gamePath ?: return "No Elin folder selected"
            val idx = p.indexOf("/Download/")
            return if (idx >= 0) p.substring(idx + 1) else p
        }
}

class ElinLauncherViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(LauncherUiState())
    val state: StateFlow<LauncherUiState> = _state.asStateFlow()

    private fun appContext(): Context = getApplication<Application>().applicationContext

    private fun prefs() = appContext().getSharedPreferences(NativeLaunch.PREFS_NAME, Context.MODE_PRIVATE)
    private fun controlsPrefs() =
        appContext().getSharedPreferences(NativeLaunch.PREFS_NATIVE_CONTROLS, Context.MODE_PRIVATE)

    init {
        refresh()
    }

    fun selectTab(tab: LauncherTab) {
        _state.update { it.copy(currentTab = tab) }
    }

    fun clearToast() {
        _state.update { it.copy(toastText = null) }
    }

    fun clearError() {
        _state.update { it.copy(errorText = null) }
    }

    fun checkStoragePermission(): Boolean {
        val ctx = appContext()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    fun refresh() {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = appContext()
            val p = prefs()
            val cp = controlsPrefs()
            val game = ElinRuntime.gameDir(ctx)
            val hasPerm = checkStoragePermission()
            val version = NativeLaunch.readGameVersion(game)
            val hasVkShaders = if (NativeShaderConverter.isAvailable()) {
                NativeShaderConverter.hasVulkanShaders(game) || NativeLaunch.hasVulkanShaders(game)
            } else {
                NativeLaunch.hasVulkanShaders(game)
            }
            val preloader = NativeLaunch.findBepInExPreloader(game)
            val hasBepDir = game != null && File(game, "BepInEx").isDirectory
            val hasDriver = DriverManager.hasDriver(ctx)
            val driverLabel = if (hasDriver) DriverManager.driverLabel(ctx) else "none"
            val nativeOk = NativeLaunch.isSupported(ctx)
            val wineOk = NativeLaunch.hasWineRuntime(ctx)
            val cacheMb = NativeLaunch.dataCacheSizeMb(ctx)

            _state.update { cur ->
                cur.copy(
                    hasStoragePermission = hasPerm,
                    gamePath = game?.absolutePath,
                    gameFolderName = game?.name,
                    gameVersion = version,
                    hasVulkanShaders = hasVkShaders,
                    nativeSupported = nativeOk,
                    hasWineRuntime = wineOk,
                    dataCacheMb = cacheMb,
                    hasImportedDriver = hasDriver,
                    driverLabel = driverLabel,
                    hasBepInExPreloader = preloader != null,
                    bepInExPreloaderName = preloader?.name,
                    hasBepInExFolder = hasBepDir,
                    resolutionMode = p.getString(NativeLaunch.KEY_NATIVE_RESOLUTION, "balanced") ?: "balanced",
                    letterbox169 = p.getBoolean(NativeLaunch.KEY_NATIVE_LETTERBOX, false),
                    textureMipmapLimit = p.getInt(NativeLaunch.KEY_NATIVE_MIPMAP_LIMIT, 0),
                    fpsCap = p.getInt(NativeLaunch.KEY_NATIVE_FPS_CAP, 60),
                    useSwappy = p.getBoolean(NativeLaunch.KEY_NATIVE_USE_SWAPPY, true),
                    gfxDirect = p.getBoolean(NativeLaunch.KEY_NATIVE_GFX_DIRECT, false),
                    vulkanDriverMode = p.getString(NativeLaunch.KEY_NATIVE_VULKAN_DRIVER_MODE, "system") ?: "system",
                    bcConvertMode = p.getString(NativeLaunch.KEY_NATIVE_BC_CONVERT, "auto") ?: "auto",
                    overlayVisible = cp.getBoolean(NativeLaunch.KEY_OVERLAY_VISIBLE, true),
                    bepInExEnabled = p.getBoolean(NativeLaunch.KEY_NATIVE_BEPINEX, false),
                    diagLogging = p.getBoolean(NativeLaunch.KEY_NATIVE_DIAG, false),
                    wineGfxDirect = ElinRuntime.isGfxDirect(ctx),
                    wineGameNativeAudio = ElinRuntime.useGameNativeAudio(ctx),
                    wineDxvkSarek = ElinRuntime.useDxvkSarek(ctx),
                    wineTuDebugSafe = ElinRuntime.useTuDebugSafe(ctx),
                    wineAudioDebug = ElinRuntime.isWineAudioDebug(ctx),
                    wineResolutionMode = ElinRuntime.resolutionMode(ctx),
                )
            }
        }
    }

    fun acceptFolder(dir: File) {
        viewModelScope.launch(Dispatchers.IO) {
            var chosen = dir
            if (!File(chosen, ElinRuntime.GAME_EXE).isFile) {
                val children = chosen.listFiles()
                val found = children?.firstOrNull { File(it, ElinRuntime.GAME_EXE).isFile }
                if (found == null) {
                    _state.update {
                        it.copy(errorText = "Elin.exe not found in that folder.")
                    }
                    return@launch
                }
                chosen = found
            }
            ElinRuntime.setGameDir(appContext(), chosen)
            _state.update { it.copy(errorText = null, toastText = "Game folder set: ${chosen.name}") }
            refresh()
        }
    }

    fun setStatusError(msg: String) {
        _state.update { it.copy(errorText = msg) }
    }

    fun importDriver(input: InputStream) {
        if (_state.value.isBusy) return
        _state.update { it.copy(isBusy = true, statusText = "Checking Vulkan driver zip…", errorText = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                input.use { DriverManager.importZip(appContext(), it) }
                prefs().edit().putString(NativeLaunch.KEY_NATIVE_VULKAN_DRIVER_MODE, "custom").apply()
                _state.update {
                    it.copy(isBusy = false, statusText = "", toastText = "Driver imported and selected")
                }
                refresh()
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isBusy = false,
                        statusText = "",
                        errorText = "Driver rejected: ${e.message ?: e.toString()}",
                    )
                }
            }
        }
    }

    fun setResolutionMode(mode: String) {
        prefs().edit().putString(NativeLaunch.KEY_NATIVE_RESOLUTION, mode).apply()
        _state.update { it.copy(resolutionMode = mode) }
    }

    fun setLetterbox169(enabled: Boolean) {
        prefs().edit().putBoolean(NativeLaunch.KEY_NATIVE_LETTERBOX, enabled).apply()
        _state.update { it.copy(letterbox169 = enabled) }
    }

    fun setTextureMipmapLimit(limit: Int) {
        prefs().edit().putInt(NativeLaunch.KEY_NATIVE_MIPMAP_LIMIT, limit).apply()
        _state.update { it.copy(textureMipmapLimit = limit) }
    }

    fun setFpsCap(cap: Int) {
        prefs().edit().putInt(NativeLaunch.KEY_NATIVE_FPS_CAP, cap).apply()
        _state.update { it.copy(fpsCap = cap) }
    }

    fun setUseSwappy(enabled: Boolean) {
        prefs().edit().putBoolean(NativeLaunch.KEY_NATIVE_USE_SWAPPY, enabled).apply()
        _state.update { it.copy(useSwappy = enabled) }
    }

    fun setGfxDirect(enabled: Boolean) {
        prefs().edit().putBoolean(NativeLaunch.KEY_NATIVE_GFX_DIRECT, enabled).apply()
        _state.update { it.copy(gfxDirect = enabled) }
    }

    fun setVulkanDriverMode(mode: String) {
        prefs().edit().putString(NativeLaunch.KEY_NATIVE_VULKAN_DRIVER_MODE, mode).apply()
        _state.update { it.copy(vulkanDriverMode = mode) }
    }

    fun setBcConvertMode(mode: String) {
        prefs().edit().putString(NativeLaunch.KEY_NATIVE_BC_CONVERT, mode).apply()
        _state.update { it.copy(bcConvertMode = mode) }
    }

    fun setOverlayVisible(visible: Boolean) {
        controlsPrefs().edit().putBoolean(NativeLaunch.KEY_OVERLAY_VISIBLE, visible).apply()
        _state.update { it.copy(overlayVisible = visible) }
    }

    fun setBepInExEnabled(enabled: Boolean) {
        prefs().edit().putBoolean(NativeLaunch.KEY_NATIVE_BEPINEX, enabled).apply()
        val msg = if (enabled && !_state.value.hasBepInExPreloader) {
            "Saved — no compatible preloader DLL found in Elin/BepInEx/core"
        } else null
        _state.update { it.copy(bepInExEnabled = enabled, toastText = msg) }
    }

    fun setDiagLogging(enabled: Boolean) {
        prefs().edit().putBoolean(NativeLaunch.KEY_NATIVE_DIAG, enabled).apply()
        _state.update { it.copy(diagLogging = enabled) }
    }

    fun convertShaders() {
        if (_state.value.isBusy) return
        val ctx = appContext()
        val game = ElinRuntime.gameDir(ctx)
        if (game == null) {
            _state.update { it.copy(errorText = "Choose a valid Elin folder first.") }
            return
        }
        _state.update { it.copy(isBusy = true, statusText = "Preparing shader converter…", errorText = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val err = NativeShaderConverter.convertGameDir(game) { fileLabel, done, total, status ->
                val msg = if (status == "backing up") {
                    "Backing up original $fileLabel…"
                } else if (status == "already converted") {
                    "$fileLabel already converted"
                } else {
                    "Converting $fileLabel ($done/$total)…"
                }
                _state.update { it.copy(statusText = msg) }
            }
            if (err == null) {
                NativeLaunch.invalidateDataCache(ctx)
                _state.update {
                    it.copy(
                        isBusy = false,
                        statusText = "",
                        hasVulkanShaders = true,
                        toastText = "Vulkan shaders converted — ready to play!",
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        isBusy = false,
                        statusText = "",
                        errorText = "Shader conversion failed: $err",
                    )
                }
            }
            refresh()
        }
    }

    fun rebuildDataCache() {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = NativeLaunch.invalidateDataCache(appContext())
            _state.update {
                it.copy(
                    toastText = if (ok) "Data cache marked for rebuild on next Play"
                    else "Could not clear data.zip.stamp",
                )
            }
            refresh()
        }
    }

    fun resetDefaults() {
        viewModelScope.launch(Dispatchers.IO) {
            NativeLaunch.resetNativeDefaults(appContext())
            _state.update { it.copy(toastText = "Native settings reset to recommended defaults") }
            refresh()
        }
    }

    fun interface LaunchReadyCallback {
        fun onReady(intent: Intent)
    }

    fun launchNative(onReady: LaunchReadyCallback) {
        if (_state.value.isBusy) return
        val ctx = appContext()
        val game = ElinRuntime.gameDir(ctx)
        if (game == null || !NativeLaunch.isSupported(ctx)) {
            _state.update { it.copy(errorText = "Choose a valid Elin folder first.") }
            return
        }
        _state.update { it.copy(isBusy = true, statusText = "Preparing native engine…", errorText = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Automatically convert PC D3D11 shaders on first launch if needed.
                if (NativeShaderConverter.isAvailable() && !NativeShaderConverter.hasVulkanShaders(game)) {
                    _state.update { it.copy(statusText = "Converting PC shaders to Vulkan…") }
                    val convErr = NativeShaderConverter.convertGameDir(game) { fileLabel, done, total, status ->
                        val msg = if (status == "backing up") {
                            "Backing up original $fileLabel…"
                        } else if (status == "already converted") {
                            "$fileLabel already converted"
                        } else {
                            "Converting $fileLabel ($done/$total)…"
                        }
                        _state.update { it.copy(statusText = msg) }
                    }
                    if (convErr != null) {
                        _state.update {
                            it.copy(
                                isBusy = false,
                                statusText = "",
                                errorText = "Shader conversion failed: $convErr",
                            )
                        }
                        return@launch
                    }
                    NativeLaunch.invalidateDataCache(ctx)
                    _state.update { it.copy(hasVulkanShaders = true) }
                }
                val intent = NativeLaunch.prepare(ctx, game) { msg ->
                    _state.update { it.copy(statusText = msg) }
                }
                val cacheMb = NativeLaunch.dataCacheSizeMb(ctx)
                _state.update { it.copy(isBusy = false, statusText = "", dataCacheMb = cacheMb) }
                launch(Dispatchers.Main) { onReady.onReady(intent) }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isBusy = false,
                        statusText = "",
                        errorText = "Native engine error: ${e.message ?: e.toString()}",
                    )
                }
            }
        }
    }
}
