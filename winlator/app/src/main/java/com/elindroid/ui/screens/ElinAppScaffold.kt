package com.elindroid.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elindroid.ui.LauncherTab
import com.elindroid.ui.LauncherUiState
import com.elindroid.ui.theme.ElinColors
import com.winlator.R

enum class ChipTone { NEUTRAL, ACCENT, SUCCESS, WARNING, DANGER, INFO }

@Composable
fun ElinAppScaffold(
    state: LauncherUiState,
    onTabSelected: (LauncherTab) -> Unit,
    onToastShown: () -> Unit,
    onPickFolder: () -> Unit,
    onRequestStorage: () -> Unit,
    onPlay: () -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
    onPickDriver: () -> Unit,
    onSelectResolution: (String) -> Unit,
    onToggleLetterbox: (Boolean) -> Unit,
    onSelectMipmap: (Int) -> Unit,
    onSelectFps: (Int) -> Unit,
    onToggleGfxDirect: (Boolean) -> Unit,
    onSelectDriverMode: (String) -> Unit,
    onSelectBcMode: (String) -> Unit,
    onToggleBepInEx: (Boolean) -> Unit,
    onToggleDiag: (Boolean) -> Unit,
    onConvertShaders: () -> Unit,
    onRebuildCache: () -> Unit,
    onResetDefaults: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.toastText) {
        val msg = state.toastText
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            onToastShown()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ElinColors.Background),
    ) {
        // Soft ambient radial glow behind the character backdrop so her silhouette blends nicely.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF283A28),
                            Color(0xFF141B14),
                            ElinColors.Background,
                        ),
                        radius = 1200f,
                    ),
                ),
        )

        // User-supplied full-screen launcher backdrop image.
        Image(
            painter = painterResource(id = R.drawable.launcher_backdrop),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alignment = Alignment.TopEnd,
            modifier = Modifier
                .fillMaxSize()
                .alpha(if (state.currentTab == LauncherTab.PLAY) 0.56f else 0.24f),
        )

        // Gentle vertical scrim so text, status badges, and cards stay legible over the artwork.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to Color(0x88101410),
                            0.32f to Color(0x40101410),
                            0.68f to Color(0xAA101410),
                            1.0f to Color(0xE8101410),
                        ),
                    ),
                ),
        )

        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                ElinTopBar(currentTab = state.currentTab)
            },
            bottomBar = {
                NavigationBar(
                    containerColor = ElinColors.SurfaceNav,
                    tonalElevation = 0.dp,
                    modifier = Modifier.border(width = 1.dp, color = ElinColors.Border),
                ) {
                    NavigationBarItem(
                        selected = state.currentTab == LauncherTab.PLAY,
                        onClick = { onTabSelected(LauncherTab.PLAY) },
                        icon = { Icon(Icons.Outlined.SportsEsports, contentDescription = "Play") },
                        label = { Text("Play", fontWeight = FontWeight.SemiBold) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = ElinColors.AccentLight,
                            selectedTextColor = ElinColors.Foreground,
                            indicatorColor = ElinColors.AccentSoft,
                            unselectedIconColor = ElinColors.Muted,
                            unselectedTextColor = ElinColors.Muted,
                        ),
                    )
                    NavigationBarItem(
                        selected = state.currentTab == LauncherTab.SETTINGS,
                        onClick = { onTabSelected(LauncherTab.SETTINGS) },
                        icon = { Icon(Icons.Outlined.Settings, contentDescription = "Settings") },
                        label = { Text("Settings", fontWeight = FontWeight.SemiBold) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = ElinColors.AccentLight,
                            selectedTextColor = ElinColors.Foreground,
                            indicatorColor = ElinColors.AccentSoft,
                            unselectedIconColor = ElinColors.Muted,
                            unselectedTextColor = ElinColors.Muted,
                        ),
                    )
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                when (state.currentTab) {
                    LauncherTab.PLAY -> PlayScreen(
                        state = state,
                        onPickFolder = onPickFolder,
                        onRequestStorage = onRequestStorage,
                        onConvertShaders = onConvertShaders,
                        onPlay = onPlay,
                        onOpenSettings = { onTabSelected(LauncherTab.SETTINGS) },
                        onToggleOverlay = onToggleOverlay,
                    )

                    LauncherTab.SETTINGS -> SettingsScreen(
                        state = state,
                        onSelectResolution = onSelectResolution,
                        onToggleLetterbox = onToggleLetterbox,
                        onSelectMipmap = onSelectMipmap,
                        onSelectFps = onSelectFps,
                        onToggleGfxDirect = onToggleGfxDirect,
                        onSelectDriverMode = onSelectDriverMode,
                        onPickDriver = onPickDriver,
                        onSelectBcMode = onSelectBcMode,
                        onToggleOverlay = onToggleOverlay,
                        onToggleBepInEx = onToggleBepInEx,
                        onToggleDiag = onToggleDiag,
                        onConvertShaders = onConvertShaders,
                        onRebuildCache = onRebuildCache,
                        onResetDefaults = onResetDefaults,
                    )
                }
            }
        }
    }
}

@Composable
private fun ElinTopBar(currentTab: LauncherTab) {
    Surface(
        color = ElinColors.SurfaceNav,
        tonalElevation = 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(ElinColors.AccentDeep),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_launcher_foreground),
                            contentDescription = "ElinDroid icon",
                            modifier = Modifier.size(34.dp),
                        )
                    }
                    Text(
                        text = if (currentTab == LauncherTab.PLAY) "ElinDroid" else "Settings",
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
                StatusChip(label = "Native Unity", tone = ChipTone.ACCENT)
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(ElinColors.Border),
            )
        }
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    borderColor: Color = ElinColors.Border,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = ElinColors.Surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
fun StatusChip(
    label: String,
    tone: ChipTone = ChipTone.NEUTRAL,
    modifier: Modifier = Modifier,
) {
    val (bg, border, fg) = when (tone) {
        ChipTone.ACCENT -> Triple(ElinColors.AccentSoft, ElinColors.Accent, ElinColors.AccentLight)
        ChipTone.SUCCESS -> Triple(ElinColors.SuccessSoft, ElinColors.Success, ElinColors.Success)
        ChipTone.WARNING -> Triple(ElinColors.WarningSoft, ElinColors.Warning, ElinColors.Warning)
        ChipTone.DANGER -> Triple(ElinColors.DangerSoft, ElinColors.Danger, ElinColors.Danger)
        ChipTone.INFO -> Triple(ElinColors.InfoSoft, ElinColors.Info, ElinColors.Info)
        ChipTone.NEUTRAL -> Triple(ElinColors.SurfaceVariant, ElinColors.BorderStrong, ElinColors.Foreground)
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(1.dp, border.copy(alpha = 0.75f), RoundedCornerShape(999.dp))
            .padding(horizontal = 9.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
        )
    }
}

@Composable
fun WarningBanner(
    text: String,
    isError: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val bg = if (isError) ElinColors.DangerSoft else ElinColors.WarningSoft
    val border = if (isError) ElinColors.Danger else ElinColors.Warning
    val icon = if (isError) Icons.Outlined.WarningAmber else Icons.Outlined.Info
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, border.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = border,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(16.dp),
        )
        Text(
            text = text,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            color = ElinColors.Foreground,
        )
    }
}

@Composable
fun SegmentedPills(
    options: List<Pair<String, String>>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { (key, label) ->
            val selected = key == selectedKey
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) ElinColors.AccentSoft else ElinColors.SurfaceVariant)
                    .border(
                        width = 1.dp,
                        color = if (selected) ElinColors.Accent else ElinColors.BorderStrong,
                        shape = RoundedCornerShape(10.dp),
                    )
                    .clickable { onSelect(key) }
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (selected) ElinColors.AccentLight else ElinColors.Foreground,
                    maxLines = 1,
                )
            }
        }
    }
}
