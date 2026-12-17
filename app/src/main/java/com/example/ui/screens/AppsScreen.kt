package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.AppFilterPolicyMode
import com.example.data.model.AppPolicyMode
import com.example.data.model.ImageFilterEngineMode
import com.example.data.model.InstalledAppInfo
import com.example.ui.GuardUiState
import com.example.ui.components.AdminLockGateCard
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun AppsScreen(
    uiState: GuardUiState,
    onUnlock: (String, (Boolean, String?) -> Unit) -> Unit,
    onSetAppFilterPolicyMode: (AppFilterPolicyMode) -> Unit,
    onSetAppPolicy: (InstalledAppInfo, AppPolicyMode) -> Unit,
    onSetAppImageEngineOverride: (InstalledAppInfo, ImageFilterEngineMode?) -> Unit,
    onToggleLockNewApps: (Boolean) -> Unit,
    onUpdateWhatsAppSubToggles: (Boolean, Boolean, Boolean, Boolean) -> Unit,
    onSetHideWhatsAppNewsOnScreen: (Boolean) -> Unit,
    onSetHideWhatsAppMuseAiOnScreen: (Boolean) -> Unit,
    onUpdateYouTubeSubToggles: (Boolean, Boolean) -> Unit,
    onRefreshApps: () -> Unit
) {
    if (!uiState.isUnlocked) {
        AdminLockGateCard(
            title = "Per-App Policy Manager Locked",
            subtitle = "Unlock with your Admin Password to configure Filtered, Trusted/Bypass, or Blocked apps.",
            cooldownSeconds = uiState.pinCooldownRemainingSeconds,
            onUnlock = onUnlock
        )
        return
    }

    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf<AppPolicyMode?>(null) }

    val waInfo = remember(uiState.installedApps) {
        uiState.installedApps.find { it.packageName == "com.whatsapp" || it.packageName == "com.whatsapp.w4b" }
    }
    val ytInfo = remember(uiState.installedApps) {
        uiState.installedApps.find { it.packageName == "com.google.android.youtube" }
    }

    val waBlockChannels = waInfo?.waBlockChannels ?: true
    val waBlockStatus = waInfo?.waBlockStatus ?: true
    val waBlockMetaAi = waInfo?.waBlockMetaAi ?: true
    val waMaskPhotos = waInfo?.waMaskProfilePhotos ?: true
    val ytBlockShorts = ytInfo?.ytBlockShorts ?: true
    val ytBlockHome = ytInfo?.ytBlockHomeFeed ?: false

    val filteredApps = remember(uiState.installedApps, searchQuery, selectedFilter) {
        uiState.installedApps.filter { app ->
            val matchesQuery = searchQuery.isBlank() ||
                app.label.contains(searchQuery.trim(), ignoreCase = true) ||
                app.packageName.contains(searchQuery.trim(), ignoreCase = true)
            val matchesFilter = selectedFilter == null || app.policyMode == selectedFilter
            matchesQuery && matchesFilter
        }
    }

    val globalPolicyMode = uiState.settings.appFilterPolicyMode
    val globalEngine = uiState.settings.imageFilterEngineMode

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Global Allowlist / Blocklist App Policy Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f))
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.FilterAlt,
                            contentDescription = "Global App Policy Mode",
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Global App Filtering Policy",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = globalPolicyMode.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        val policyModes = listOf(
                            AppFilterPolicyMode.ALLOWLIST_DEFAULT_FILTER,
                            AppFilterPolicyMode.BLOCKLIST_DEFAULT_ALLOW
                        )
                        policyModes.forEachIndexed { index, mode ->
                            SegmentedButton(
                                selected = globalPolicyMode == mode,
                                onClick = { onSetAppFilterPolicyMode(mode) },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = policyModes.size),
                                modifier = Modifier.testTag("global_policy_${mode.name.lowercase()}")
                            ) {
                                Text(
                                    text = if (mode == AppFilterPolicyMode.ALLOWLIST_DEFAULT_FILTER) {
                                        "Filter All Except Whitelisted"
                                    } else {
                                        "Allow All Except Blacklisted"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Text(
                        text = "Phone Dialer, Home Launcher, System UI, Settings & Keyboards are automatically exempted.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // New-App Guard Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.NewReleases,
                        contentDescription = "New App Guard",
                        tint = MaterialTheme.colorScheme.secondary
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Lock Newly Installed Apps",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = if (uiState.settings.lockNewAppsUntilApproved) {
                                "New installs are Blocked until Admin approves them."
                            } else {
                                "New installs automatically default to Filtered."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = uiState.settings.lockNewAppsUntilApproved,
                        onCheckedChange = onToggleLockNewApps,
                        modifier = Modifier.testTag("lock_new_apps_switch")
                    )
                }
            }
        }

        // App-Specific Granular Controls: WhatsApp & YouTube
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("WhatsApp & WhatsApp Business Guards", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "com.whatsapp • com.whatsapp.w4b (keeps 1-on-1 & group chats working)",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SubToggleRow(
                        label = "Hide WhatsApp Muse AI On Screen (Visual Blackout)",
                        checked = uiState.settings.hideWhatsAppMuseAiOnScreen,
                        tag = "wa_hide_muse_ai_onscreen_switch",
                        onCheckedChange = onSetHideWhatsAppMuseAiOnScreen
                    )
                    SubToggleRow(
                        label = "Block WhatsApp Muse AI & Meta AI Endpoints (DNS)",
                        checked = waBlockMetaAi,
                        tag = "wa_block_meta_ai_switch",
                        onCheckedChange = { onUpdateWhatsAppSubToggles(waBlockChannels, waBlockStatus, it, waMaskPhotos) }
                    )
                    SubToggleRow(
                        label = "Hide News & Channels Panels On Screen (Visual Blackout)",
                        checked = uiState.settings.hideWhatsAppNewsOnScreen,
                        tag = "wa_hide_news_onscreen_switch",
                        onCheckedChange = onSetHideWhatsAppNewsOnScreen
                    )
                    SubToggleRow(
                        label = "Block News, Channels & Updates (DNS)",
                        checked = waBlockChannels,
                        tag = "wa_block_channels_switch",
                        onCheckedChange = { onUpdateWhatsAppSubToggles(it, waBlockStatus, waBlockMetaAi, waMaskPhotos) }
                    )
                    SubToggleRow(
                        label = "Block Status & Stories Media",
                        checked = waBlockStatus,
                        tag = "wa_block_status_switch",
                        onCheckedChange = { onUpdateWhatsAppSubToggles(waBlockChannels, it, waBlockMetaAi, waMaskPhotos) }
                    )
                    SubToggleRow(
                        label = "Mask Profile Photos",
                        checked = waMaskPhotos,
                        tag = "wa_mask_photos_switch",
                        onCheckedChange = { onUpdateWhatsAppSubToggles(waBlockChannels, waBlockStatus, waBlockMetaAi, it) }
                    )
                }
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("YouTube Feed & Shorts Guards", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "com.google.android.youtube",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SubToggleRow(
                        label = "Block YouTube Shorts",
                        checked = ytBlockShorts,
                        tag = "yt_block_shorts_switch",
                        onCheckedChange = { onUpdateYouTubeSubToggles(it, ytBlockHome) }
                    )
                    SubToggleRow(
                        label = "Block Home Recommendations Feed",
                        checked = ytBlockHome,
                        tag = "yt_block_home_switch",
                        onCheckedChange = { onUpdateYouTubeSubToggles(ytBlockShorts, it) }
                    )
                }
            }
        }

        // Search & Filter Chips
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search installed apps...") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Search apps") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("apps_search_input")
                )
                IconButton(
                    onClick = onRefreshApps,
                    modifier = Modifier.testTag("apps_refresh_button")
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh app list")
                }
            }
        }

        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(
                        selected = selectedFilter == null,
                        onClick = { selectedFilter = null },
                        label = { Text("All (${uiState.installedApps.size})") }
                    )
                }
                items(AppPolicyMode.entries) { mode ->
                    val count = uiState.installedApps.count { it.policyMode == mode }
                    val chipLabel = policyModeDisplayLabel(mode, globalPolicyMode)
                    FilterChip(
                        selected = selectedFilter == mode,
                        onClick = { selectedFilter = mode },
                        label = { Text("$chipLabel ($count)") }
                    )
                }
            }
        }

        if (filteredApps.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                ) {
                    Text(
                        text = "No matching launcher apps found.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(20.dp)
                    )
                }
            }
        } else {
            items(filteredApps, key = { it.packageName }) { appInfo ->
                AppPolicyRowCard(
                    appInfo = appInfo,
                    globalPolicyMode = globalPolicyMode,
                    globalEngine = globalEngine,
                    onSelectMode = { onSetAppPolicy(appInfo, it) },
                    onSelectEngineOverride = { onSetAppImageEngineOverride(appInfo, it) }
                )
            }
        }
    }
}

@Composable
private fun SubToggleRow(
    label: String,
    checked: Boolean,
    tag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}

private fun policyModeDisplayLabel(
    mode: AppPolicyMode,
    globalPolicyMode: AppFilterPolicyMode
): String = when (mode) {
    AppPolicyMode.FILTERED -> if (globalPolicyMode == AppFilterPolicyMode.BLOCKLIST_DEFAULT_ALLOW) "Blacklisted" else "Filtered"
    AppPolicyMode.TRUSTED_BYPASS -> if (globalPolicyMode == AppFilterPolicyMode.BLOCKLIST_DEFAULT_ALLOW) "Allowed" else "Whitelisted"
    AppPolicyMode.BLOCKED -> "Blocked"
}

@Composable
private fun AppPolicyRowCard(
    appInfo: InstalledAppInfo,
    globalPolicyMode: AppFilterPolicyMode,
    globalEngine: ImageFilterEngineMode,
    onSelectMode: (AppPolicyMode) -> Unit,
    onSelectEngineOverride: (ImageFilterEngineMode?) -> Unit
) {
    var engineMenuExpanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column {
                Text(
                    text = appInfo.label,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = appInfo.packageName,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val modes = listOf(AppPolicyMode.FILTERED, AppPolicyMode.TRUSTED_BYPASS, AppPolicyMode.BLOCKED)
                modes.forEachIndexed { index, mode ->
                    SegmentedButton(
                        selected = appInfo.policyMode == mode,
                        onClick = { onSelectMode(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                        modifier = Modifier.testTag("app_policy_${appInfo.packageName}_${mode.name.lowercase()}")
                    ) {
                        Text(
                            text = policyModeDisplayLabel(mode, globalPolicyMode),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1
                        )
                    }
                }
            }

            if (appInfo.policyMode == AppPolicyMode.FILTERED) {
                val activeOverride = appInfo.imageEngineOverride
                val buttonText = if (activeOverride == null) {
                    "Image Engine: Default (${globalEngine.shortLabel})"
                } else {
                    "Image Engine: ${activeOverride.label}"
                }

                Box {
                    OutlinedButton(
                        onClick = { engineMenuExpanded = true },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                            .testTag("app_engine_dropdown_${appInfo.packageName}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = buttonText,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = Icons.Filled.ArrowDropDown,
                            contentDescription = "Choose per-app image filtering engine",
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    DropdownMenu(
                        expanded = engineMenuExpanded,
                        onDismissRequest = { engineMenuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Global Default (${globalEngine.shortLabel})") },
                            onClick = {
                                engineMenuExpanded = false
                                onSelectEngineOverride(null)
                            }
                        )
                        ImageFilterEngineMode.entries.forEach { engine ->
                            DropdownMenuItem(
                                text = { Text(engine.label) },
                                onClick = {
                                    engineMenuExpanded = false
                                    onSelectEngineOverride(engine)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
