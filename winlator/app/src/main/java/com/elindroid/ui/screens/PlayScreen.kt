package com.elindroid.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elindroid.ui.LauncherUiState
import com.elindroid.ui.ReadinessTone
import com.elindroid.ui.theme.ElinColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayScreen(
    state: LauncherUiState,
    onPickFolder: () -> Unit,
    onRequestStorage: () -> Unit,
    onConvertShaders: () -> Unit,
    onPlay: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
) {
    val readinessChipTone = when (state.readinessTone) {
        ReadinessTone.READY -> ChipTone.SUCCESS
        ReadinessTone.PREPARING -> ChipTone.INFO
        ReadinessTone.SETUP -> ChipTone.WARNING
        ReadinessTone.PC_SHADERS -> ChipTone.DANGER
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Let the backdrop artwork breathe at the top of the Play hero screen.
        Spacer(modifier = Modifier.height(68.dp))

        // Hero title banner anchored gently over the lower half of the backdrop.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Elin",
                    fontSize = 32.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = ElinColors.Foreground,
                )
                Text(
                    text = buildString {
                        append("Lafrontier · RPG")
                        if (!state.gameVersion.isNullOrBlank()) {
                            append(" · ")
                            append(state.gameVersion)
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = ElinColors.Foreground.copy(alpha = 0.85f),
                )
            }
            StatusChip(label = state.readinessLabel, tone = readinessChipTone)
        }

        // Error or permission banners
        if (!state.hasStoragePermission) {
            WarningBanner(
                text = "All files access is required so ElinDroid can read your Elin folder.",
                isError = false,
            )
            OutlinedButton(
                onClick = onRequestStorage,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = ElinColors.Surface,
                    contentColor = ElinColors.Warning,
                ),
            ) {
                Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Grant All Files Access")
            }
        }

        if (state.errorText != null) {
            WarningBanner(text = state.errorText, isError = true)
        }

        if (state.gamePath != null && !state.hasVulkanShaders) {
            WarningBanner(
                text = "This folder still has PC (Direct3D 11) shaders. Tap Convert Shaders (or Play) to convert them on your phone — originals are backed up automatically.",
                isError = false,
            )
            OutlinedButton(
                onClick = onConvertShaders,
                enabled = !state.isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = ElinColors.Surface,
                    contentColor = ElinColors.AccentLight,
                ),
            ) {
                Text(if (state.isBusy) "Converting…" else "Convert Shaders to Vulkan", fontWeight = FontWeight.SemiBold)
            }
        }

        // Game Folder + Primary Play Action Card
        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "GAME FOLDER",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = ElinColors.Muted,
                        letterSpacing = 0.8.sp,
                    )
                    Text(
                        text = state.displayFolderPath,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = onPickFolder,
                    enabled = !state.isBusy,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.height(42.dp),
                ) {
                    Icon(
                        Icons.Outlined.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = ElinColors.AccentLight,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Folder", fontSize = 12.sp, color = ElinColors.Foreground)
                }
            }

            if (state.isBusy) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(999.dp)),
                        color = ElinColors.Accent,
                        trackColor = ElinColors.SurfaceVariant,
                    )
                    Text(
                        text = state.statusText.ifBlank { "Preparing native engine…" },
                        style = MaterialTheme.typography.bodySmall,
                        color = ElinColors.AccentLight,
                    )
                }
            }

            val canPlay = state.gamePath != null && state.nativeSupported && !state.isBusy
            Button(
                onClick = if (state.gamePath == null) onPickFolder else onPlay,
                enabled = !state.isBusy && (state.gamePath == null || state.nativeSupported),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ElinColors.Accent,
                    contentColor = Color.White,
                    disabledContainerColor = ElinColors.SurfaceVariant,
                    disabledContentColor = ElinColors.Muted,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
            ) {
                Icon(
                    imageVector = if (state.gamePath == null) Icons.Outlined.FolderOpen else Icons.Outlined.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = when {
                        state.isBusy -> "Preparing…"
                        state.gamePath == null -> "Choose Elin Folder"
                        !state.nativeSupported -> "Native Engine Missing"
                        else -> "Play Elin"
                    },
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            if (!canPlay && state.gamePath != null && !state.nativeSupported) {
                Text(
                    text = "This APK does not bundle the native Unity player files.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ElinColors.Danger,
                )
            }
        }

        // Active Profile Strip Card
        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "ACTIVE PROFILE",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = ElinColors.Muted,
                    letterSpacing = 0.8.sp,
                )
                Text(
                    text = "Configure →",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ElinColors.AccentLight,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onOpenSettings() }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StatusChip(state.resolutionShortPill, ChipTone.NEUTRAL)
                StatusChip(state.fpsShortPill, ChipTone.NEUTRAL)
                StatusChip(state.driverShortPill, ChipTone.NEUTRAL)
                StatusChip(
                    label = if (state.bepInExEnabled && state.hasBepInExPreloader) "Mods: On" else "Mods: Off",
                    tone = if (state.bepInExEnabled && state.hasBepInExPreloader) ChipTone.ACCENT else ChipTone.NEUTRAL,
                )
            }
        }

        // Quick Controls & Safety Card
        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "On-screen Touch Pad",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "Show customizable buttons over Elin. You can also toggle it in-game.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Switch(
                    checked = state.overlayVisible,
                    onCheckedChange = onToggleOverlay,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = ElinColors.Accent,
                        uncheckedThumbColor = ElinColors.Muted,
                        uncheckedTrackColor = ElinColors.SurfaceVariant,
                    ),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(ElinColors.Border),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(ElinColors.SuccessSoft)
                        .border(1.dp, ElinColors.Success.copy(alpha = 0.5f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.Shield,
                        contentDescription = null,
                        tint = ElinColors.Success,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = "Saves & User Data Protected",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Stored in internal userdata/Save and kept safe when Elin updates or data cache rebuilds.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        // Quiet footer hint on native-only builds without noisy dev jargon.
        if (!state.hasWineRuntime) {
            Text(
                text = "Runs natively on Android Vulkan. Settings apply on your next launch.",
                style = MaterialTheme.typography.bodySmall,
                color = ElinColors.Muted,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
    }
}
