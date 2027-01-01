package com.elindroid.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cached
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elindroid.ui.LauncherUiState
import com.elindroid.ui.theme.ElinColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    state: LauncherUiState,
    onSelectResolution: (String) -> Unit,
    onToggleLetterbox: (Boolean) -> Unit,
    onSelectMipmap: (Int) -> Unit,
    onSelectFps: (Int) -> Unit,
    onToggleGfxDirect: (Boolean) -> Unit,
    onSelectDriverMode: (String) -> Unit,
    onPickDriver: () -> Unit,
    onSelectBcMode: (String) -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
    onToggleBepInEx: (Boolean) -> Unit,
    onToggleDiag: (Boolean) -> Unit,
    onConvertShaders: () -> Unit,
    onRebuildCache: () -> Unit,
    onResetDefaults: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Card 1: Display & Graphics
        GlassCard {
            SectionHeader("DISPLAY & GRAPHICS")

            SettingLabelWithBadge(
                title = "Render Resolution",
                subtitle = "Controls the internal Vulkan buffer size before scaling to the screen.",
                badge = "Native",
                tone = ChipTone.SUCCESS,
            )
            SegmentedPills(
                options = listOf(
                    "720p" to "Fast 720p",
                    "balanced" to "Balanced",
                    "native" to "Full Native",
                ),
                selectedKey = state.resolutionMode,
                onSelect = onSelectResolution,
            )

            SettingDivider()

            SwitchRow(
                title = "16:9 Letterbox",
                subtitle = "Centers Elin in a 16:9 frame with black side margins instead of filling ultrawide.",
                badge = "Native",
                badgeTone = ChipTone.SUCCESS,
                checked = state.letterbox169,
                onCheckedChange = onToggleLetterbox,
            )

            SettingDivider()

            SettingLabelWithBadge(
                title = "Texture Detail",
                subtitle = "Drops the top mipmap levels to save RAM and reduce heat.",
                badge = "Native",
                tone = ChipTone.SUCCESS,
            )
            SegmentedPills(
                options = listOf(
                    "0" to "Full",
                    "1" to "Half RAM",
                    "2" to "Quarter",
                ),
                selectedKey = state.textureMipmapLimit.toString(),
                onSelect = { onSelectMipmap(it.toIntOrNull() ?: 0) },
            )
        }

        // Card 2: Performance & Frame Pacing
        GlassCard {
            SectionHeader("PERFORMANCE & FRAME PACING")

            SettingLabelWithBadge(
                title = "Frame Rate Cap",
                subtitle = "Sets Elin's targetFrameRate cap on Android (Unlimited = 120).",
                badge = "Native",
                tone = ChipTone.SUCCESS,
            )
            SegmentedPills(
                options = listOf(
                    "30" to "30",
                    "45" to "45",
                    "60" to "60",
                    "120" to "Unlimited",
                ),
                selectedKey = state.fpsCap.toString(),
                onSelect = { onSelectFps(it.toIntOrNull() ?: 60) },
            )

            SettingDivider()

            SwitchRow(
                title = "Single-Thread Graphics",
                subtitle = "Passes -force-gfx-direct. Can improve stability, usually slower.",
                badge = "Native",
                badgeTone = ChipTone.SUCCESS,
                checked = state.gfxDirect,
                onCheckedChange = onToggleGfxDirect,
            )
        }

        // Card 3: Vulkan Driver
        GlassCard {
            SectionHeader("VULKAN DRIVER")

            SettingLabelWithBadge(
                title = "Driver Selection",
                subtitle = "Choose the phone's built-in Adreno driver or an imported Turnip HAL package.",
                badge = "Native",
                tone = ChipTone.SUCCESS,
            )
            SegmentedPills(
                options = listOf(
                    "system" to "System Adreno",
                    "custom" to "Custom Turnip",
                ),
                selectedKey = state.vulkanDriverMode,
                onSelect = onSelectDriverMode,
            )

            if (state.vulkanDriverMode == "custom") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (state.hasImportedDriver) "Imported: ${state.driverLabel}"
                        else "No Turnip driver zip imported yet.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = onPickDriver,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.height(40.dp),
                    ) {
                        Icon(Icons.Outlined.FolderZip, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (state.hasImportedDriver) "Replace .zip" else "Import .zip", fontSize = 12.sp)
                    }
                }
                if (!state.hasImportedDriver) {
                    WarningBanner(
                        text = "No driver zip imported — Elin will fall back to System Adreno until you import one.",
                        isError = false,
                    )
                }
            }

            SettingDivider()

            SettingLabelWithBadge(
                title = "BC Texture Transcode",
                subtitle = "Re-encodes PC BC textures to ETC2/EAC. Auto is recommended (Adreno 710 reads BC natively).",
                badge = "Native",
                tone = ChipTone.SUCCESS,
            )
            SegmentedPills(
                options = listOf(
                    "auto" to "Auto",
                    "on" to "Force On",
                    "off" to "Off",
                ),
                selectedKey = state.bcConvertMode,
                onSelect = onSelectBcMode,
            )
        }

        // Card 4: Controls, Mods & Maintenance
        GlassCard {
            SectionHeader("CONTROLS, MODS & MAINTENANCE")

            SwitchRow(
                title = "Show Virtual Pad",
                subtitle = "Displays the customizable on-screen buttons and D-pad over Elin.",
                badge = "Native",
                badgeTone = ChipTone.SUCCESS,
                checked = state.overlayVisible,
                onCheckedChange = onToggleOverlay,
            )

            SettingDivider()

            SwitchRow(
                title = "BepInEx Mod Loader",
                subtitle = if (state.hasBepInExPreloader) {
                    "Preloader found: ${state.bepInExPreloaderName}"
                } else {
                    "No compatible preloader DLL found in Elin/BepInEx/core."
                },
                badge = "Experimental",
                badgeTone = ChipTone.WARNING,
                checked = state.bepInExEnabled,
                onCheckedChange = onToggleBepInEx,
            )
            if (state.bepInExEnabled && !state.hasBepInExPreloader) {
                WarningBanner(
                    text = "BepInEx 6 uses BepInEx.Preloader.Unity.dll rather than the older BepInEx.Preloader.dll, and ARM64 mod support is still experimental. Turn Off if Elin fails to boot.",
                    isError = false,
                )
            } else if (state.bepInExEnabled) {
                WarningBanner(
                    text = "Experimental: turn this Off if Elin crashes on startup after enabling mods.",
                    isError = false,
                )
            }

            SettingDivider()

            SwitchRow(
                title = "Diagnostics Logging",
                subtitle = "Enables ELINDROID_DIAG=1 for per-second Vulkan counters and memory stats in logcat.",
                badge = "Native",
                badgeTone = ChipTone.SUCCESS,
                checked = state.diagLogging,
                onCheckedChange = onToggleDiag,
            )

            SettingDivider()

            OutlinedButton(
                onClick = onConvertShaders,
                enabled = !state.isBusy && state.gamePath != null,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
            ) {
                Icon(Icons.Outlined.Cached, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (state.hasVulkanShaders) "Re-convert Shaders to Vulkan" else "Convert Shaders to Vulkan",
                    fontSize = 12.sp,
                    maxLines = 1,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onRebuildCache,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                ) {
                    Icon(Icons.Outlined.Cached, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (state.dataCacheMb > 0) "Rebuild (${state.dataCacheMb} MB)" else "Rebuild Cache",
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                }
                OutlinedButton(
                    onClick = onResetDefaults,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ElinColors.Foreground),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                ) {
                    Icon(Icons.Outlined.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Reset Defaults", fontSize = 11.sp, maxLines = 1)
                }
            }
        }

        // Card 5: Legacy Wine options (only shown when the Wine runtime is actually bundled).
        if (state.hasWineRuntime) {
            GlassCard(borderColor = ElinColors.Warning.copy(alpha = 0.55f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionHeader("LEGACY WINE-ONLY OPTIONS")
                    StatusChip(label = "Not used in Native", tone = ChipTone.WARNING)
                }

                WarningBanner(
                    text = "These options belong only to the legacy Wine/Proton fallback and do not affect Native Unity.",
                    isError = false,
                )

                WineOnlyItem("Direct AAudio (gamenative-audio)", if (state.wineGameNativeAudio) "On" else "Off")
                WineOnlyItem("DXVK 1.x Compatibility (Sarek 1.11)", if (state.wineDxvkSarek) "On" else "Off")
                WineOnlyItem("Turnip Safe Mode (TU_DEBUG)", if (state.wineTuDebugSafe) "On" else "Off")
                WineOnlyItem("Verbose Wine Audio Log (+mmdevapi, +alsa)", if (state.wineAudioDebug) "On" else "Off")
                WineOnlyItem("Wine Single-Thread Rendering", if (state.wineGfxDirect) "On" else "Off")
                WineOnlyItem("Wine Display Resolution", state.wineResolutionMode)
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        color = ElinColors.AccentLight,
        letterSpacing = 0.9.sp,
    )
}

@Composable
private fun SettingDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(ElinColors.Border),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingLabelWithBadge(
    title: String,
    subtitle: String,
    badge: String,
    tone: ChipTone,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
            )
            StatusChip(label = badge, tone = tone)
        }
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    badge: String,
    badgeTone: ChipTone,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                )
                StatusChip(label = badge, tone = badgeTone)
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = ElinColors.Accent,
                uncheckedThumbColor = ElinColors.Muted,
                uncheckedTrackColor = ElinColors.SurfaceVariant,
            ),
        )
    }
}

@Composable
private fun WineOnlyItem(name: String, savedValue: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = name,
            fontSize = 12.sp,
            color = ElinColors.Muted,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        StatusChip(label = "Wine · $savedValue", tone = ChipTone.NEUTRAL)
    }
}
