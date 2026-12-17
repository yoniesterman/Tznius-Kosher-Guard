package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.ActivityEventType
import com.example.data.model.AppFilterPolicyMode
import com.example.data.model.AppPolicyMode
import com.example.ui.GuardUiState
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberOnContainer
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.vpn.DnsRuleEngine
import com.example.vpn.TzniusVpnService

@Composable
fun StatusScreen(
    uiState: GuardUiState,
    onToggleVpn: (Boolean) -> Unit,
    onOpenSafeBrowser: (String?) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestDeviceAdmin: () -> Unit,
    onActivateKidProofLockdown: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestUnlockDialog: () -> Unit,
    onRelockNow: () -> Unit,
    onChromeDnsAckChange: (Boolean) -> Unit,
    onNavigateToActivity: () -> Unit,
    onResetVisionDiagnostics: () -> Unit = {}
) {
    val todayCutoff = remember { System.currentTimeMillis() - 24L * 60L * 60L * 1000L }
    val todayLogs = remember(uiState.activityLogs) {
        uiState.activityLogs.filter { it.timestamp >= todayCutoff }
    }
    val dnsBlockedToday = todayLogs
        .filter { it.eventType == ActivityEventType.DNS_BLOCKED.name }
        .sumOf { it.triggerCount }
    val shortFormToday = todayLogs
        .filter { it.eventType == ActivityEventType.SHORT_FORM_VIDEO.name }
        .sumOf { it.triggerCount }
    val skinMasksToday = todayLogs
        .filter { it.eventType == ActivityEventType.SKIN_MASKED.name }
        .sumOf { it.triggerCount }

    val enabledCategoriesCount = uiState.categories.count { it.enabled }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Expressive Hero Shield Banner
        item {
            val allActive = uiState.isVpnActive && uiState.isAccessibilityShieldActive
            val heroGradient = if (allActive) {
                Brush.linearGradient(
                    colors = listOf(Color(0xFF065F46), Color(0xFF0D2847))
                )
            } else {
                Brush.linearGradient(
                    colors = listOf(Color(0xFF0F223A), Color(0xFF1E3A5F))
                )
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(26.dp),
                colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(heroGradient)
                        .padding(22.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(54.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Shield,
                                        contentDescription = "Protection Status",
                                        tint = if (allActive) Color(0xFF34D399) else Color(0xFFFBBF24),
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column {
                                    Text(
                                        text = when {
                                            allActive -> "Full Shield Active"
                                            uiState.isAccessibilityShieldActive -> "Accessibility Shield Active"
                                            uiState.isVpnActive -> "DNS Shield Active"
                                            else -> "Protection Standby"
                                        },
                                        style = MaterialTheme.typography.headlineSmall,
                                        color = Color.White
                                    )
                                    val modeBadges = buildList {
                                        if (uiState.isDowntimeActive) add("Downtime Freeze ACTIVE")
                                        if (uiState.settings.browserWhitelistOnlyMode) add("Whitelist-Only ON")
                                        add(uiState.settings.visualFilterMode.label)
                                        if (uiState.isAccessibilityShieldActive) add("Zero Timer Pill")
                                        if (uiState.settings.customOcrBlackoutWords.isNotEmpty()) {
                                            add("${uiState.settings.customOcrBlackoutWords.size} custom words")
                                        }
                                    }
                                    Text(
                                        text = modeBadges.joinToString(" • "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White.copy(alpha = 0.85f)
                                    )
                                }
                            }
                        }

                        // Lock / Unlock Admin Pill Bar
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color.White.copy(alpha = 0.12f)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = if (uiState.isUnlocked) Icons.Filled.LockOpen else Icons.Filled.Lock,
                                        contentDescription = null,
                                        tint = if (uiState.isUnlocked) Color(0xFF34D399) else Color(0xFFFDE68A),
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    val mins = uiState.autoLockRemainingSeconds / 60
                                    val secs = uiState.autoLockRemainingSeconds % 60
                                    Text(
                                        text = if (uiState.isUnlocked) {
                                            "Admin Unlocked • Auto-lock ${mins}m ${secs}s"
                                        } else {
                                            "Settings & Policy Engine Locked"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White
                                    )
                                }

                                if (uiState.isUnlocked) {
                                    FilledTonalButton(
                                        onClick = onRelockNow,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier.testTag("status_relock_button")
                                    ) {
                                        Text("Relock", style = MaterialTheme.typography.labelMedium)
                                    }
                                } else {
                                    FilledTonalButton(
                                        onClick = onRequestUnlockDialog,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier.testTag("status_unlock_button")
                                    ) {
                                        Text("Unlock", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 1b. Active App Policy & Image Filter Engine Summary
        item {
            val policyMode = uiState.settings.appFilterPolicyMode
            val engineMode = uiState.settings.imageFilterEngineMode
            val filteredCount = uiState.installedApps.count { it.policyMode == AppPolicyMode.FILTERED }
            val whitelistedCount = uiState.installedApps.count { it.policyMode == AppPolicyMode.TRUSTED_BYPASS }
            val blockedCount = uiState.installedApps.count { it.policyMode == AppPolicyMode.BLOCKED }
            val overrideCount = uiState.installedApps.count { it.imageEngineOverride != null }

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("status_policy_engine_card"),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "App Policy & Image Engine",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = "${policyMode.shortLabel} • ${engineMode.shortLabel}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Text(
                        text = "Policy: ${policyMode.label}\nEngine: ${engineMode.label}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        TelemetryStatPill(
                            label = if (policyMode == AppFilterPolicyMode.BLOCKLIST_DEFAULT_ALLOW) "Blacklisted" else "Filtered Apps",
                            value = filteredCount.toString(),
                            accent = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryStatPill(
                            label = if (policyMode == AppFilterPolicyMode.BLOCKLIST_DEFAULT_ALLOW) "Allowed" else "Whitelisted",
                            value = whitelistedCount.toString(),
                            accent = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryStatPill(
                            label = "Blocked",
                            value = blockedCount.toString(),
                            accent = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (overrideCount > 0) {
                        Text(
                            text = "$overrideCount app(s) using custom per-app image engine override",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        // 2. Zero-Timer Safe Browser & ML Kit Photo Shield Launch Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Public,
                                contentDescription = "Tznius Safe Browser",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Tznius Safe Browser (ML Kit Shield)",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "${uiState.settings.visualFilterMode.label} • ${uiState.settings.visionStrictness.label} • Zero screen-share timer • Near-zero battery",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Text(
                        text = "Inspects real web photos with Google ML Kit Person & Face neural networks BEFORE rendering — ignores logos & whiteboards, 100% opaque, and strips WhatsApp Web Muse AI & Channels cleanly.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { onOpenSafeBrowser(null) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("open_safe_browser_button")
                        ) {
                            Icon(Icons.Filled.Public, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Safe Browser")
                        }
                        FilledTonalButton(
                            onClick = { onOpenSafeBrowser("https://web.whatsapp.com") },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("open_whatsapp_web_button")
                        ) {
                            Icon(Icons.Filled.Chat, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("WhatsApp Web")
                        }
                    }
                }
            }
        }

        // 3. Today's Telemetry Summary Strip (clickable -> Activity tab)
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onNavigateToActivity)
                    .testTag("status_telemetry_card"),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "24-Hour Shield Telemetry",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "View Logs →",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        TelemetryStatPill(
                            label = "DNS Blocked",
                            value = dnsBlockedToday.toString(),
                            accent = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryStatPill(
                            label = "Short-Form",
                            value = shortFormToday.toString(),
                            accent = AmberWarning,
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryStatPill(
                            label = "Skin Masks",
                            value = skinMasksToday.toString(),
                            accent = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // 3b. Live On-Screen Capture & Vision Pipeline Diagnostics
        item {
            val diag = uiState.visionDiagnostics
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vision_diagnostics_card"),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Analytics,
                                contentDescription = "Vision Pipeline Diagnostics",
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "Vision Pipeline Diagnostics",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = when {
                                        !uiState.isAccessibilityShieldActive ->
                                            "Accessibility Shield inactive — enable below to inspect apps"
                                        diag.mlModelsReady ->
                                            "Bundled ML Kit Ready (Pose + Face + Selfie)"
                                        else ->
                                            "Bundled ML Kit initializing..."
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (diag.mlModelsReady && uiState.isAccessibilityShieldActive) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }

                        TextButton(
                            onClick = onResetVisionDiagnostics,
                            modifier = Modifier.testTag("reset_vision_diagnostics_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "Reset Diagnostics",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Reset")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        DiagnosticCounterTile(
                            label = "Screenshots Captured",
                            value = diag.screenshotsCaptured.toString(),
                            accent = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("diag_screenshots_captured")
                        )
                        DiagnosticCounterTile(
                            label = "Images Evaluated",
                            value = diag.imagesEvaluated.toString(),
                            accent = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("diag_images_evaluated")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        DiagnosticCounterTile(
                            label = "Pose / Seg Hits",
                            value = diag.poseOrSegmentationHits.toString(),
                            accent = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("diag_pose_seg_hits")
                        )
                        DiagnosticCounterTile(
                            label = "Overlays Drawn",
                            value = diag.overlaysDrawn.toString(),
                            accent = AmberWarning,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("diag_overlays_drawn")
                        )
                    }

                    if (diag.activePackage.isNotBlank()) {
                        Text(
                            text = "Last inspected app: ${diag.activePackage}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    val lastErr = diag.lastErrorMessage
                    if (!lastErr.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("diag_last_error_banner")
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Warning,
                                    contentDescription = "Capture or ML Kit Error",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Last Error: $lastErr",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = "No Errors",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "No capture or ML Kit errors recorded",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Core Protection Engines Controls
        item {
            Text(
                text = "Protection Engines",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }

        // System-Wide Accessibility Shield (Regular Apps: Chrome, Native WhatsApp, etc.)
        item {
            val a11ySubtitle = buildString {
                append("${uiState.settings.visualFilterMode.label} • ${uiState.settings.visionStrictness.label}")
                append(" • Chrome, native WhatsApp Muse/Channels & regular apps • Zero screen-share timer")
                if (uiState.isAccessibilityShieldActive && uiState.activeVisualCoverCount > 0) {
                    append(" • ${uiState.activeVisualCoverCount} active cover(s)")
                }
            }
            EngineControlCard(
                icon = Icons.Filled.Visibility,
                title = "System-Wide Accessibility Shield",
                subtitle = a11ySubtitle,
                isActive = uiState.isAccessibilityShieldActive,
                activeLabel = "Active (Zero Timer)",
                inactiveLabel = "Enable in Accessibility",
                primaryButtonText = if (uiState.isAccessibilityShieldActive) "Manage" else "Enable Shield",
                buttonTag = "open_accessibility_shield_button",
                onPrimaryClick = {
                    if (uiState.isAccessibilityShieldActive && !uiState.isUnlocked) {
                        onRequestUnlockDialog()
                    } else {
                        onOpenAccessibilitySettings()
                    }
                }
            )
        }

        // Local DNS VPN Shield control
        item {
            EngineControlCard(
                icon = Icons.Filled.Dns,
                title = "Local DNS VPN Shield",
                subtitle = "10.0.0.2/32 → 10.0.0.1 • AdGuard Family (${TzniusVpnService.ADGUARD_FAMILY_DNS}) • $enabledCategoriesCount categories • Anti-DoH",
                isActive = uiState.isVpnActive,
                activeLabel = "Filtering Active",
                inactiveLabel = "Stopped",
                primaryButtonText = if (uiState.isVpnActive) "Stop VPN" else "Start DNS Shield",
                buttonTag = "toggle_vpn_button",
                onPrimaryClick = {
                    if (uiState.isVpnActive && !uiState.isUnlocked) {
                        onRequestUnlockDialog()
                    } else {
                        onToggleVpn(!uiState.isVpnActive)
                    }
                }
            )
        }

        item {
            val lock = uiState.lockdownStatus
            EngineControlCard(
                icon = Icons.Filled.AdminPanelSettings,
                title = "Kid-Proof OS Lockdown",
                subtitle = when {
                    lock.isFullLockdownActive ->
                        "${lock.activeLocksCount}/${lock.totalCoreLocks} OS locks active • Uninstall, Force Stop, Clear Data, VPN & Safe Boot blocked"
                    lock.isOwnerProvisioned ->
                        "Device Owner ready • Tap to enforce Always-On VPN Lockdown, Uninstall Block & Force-Stop Lock"
                    lock.isAdminActive ->
                        "Device Admin active • Run the one-time ADB command in Settings to lock Device Owner + Accessibility Shield"
                    else ->
                        "Sideload APK + Device Owner ready • Enable Device Admin or provision Device Owner so kids cannot disable"
                },
                isActive = lock.isFullLockdownActive || lock.isAdminActive,
                activeLabel = when {
                    lock.isFullLockdownActive -> "Kid-Proof (${lock.activeLocksCount}/${lock.totalCoreLocks})"
                    lock.isOwnerProvisioned -> "Maintenance Mode"
                    else -> "Device Admin Active"
                },
                inactiveLabel = "Setup Needed",
                primaryButtonText = when {
                    lock.isFullLockdownActive -> "Manage Locks"
                    lock.isOwnerProvisioned -> "Engage OS Lock"
                    else -> "Activate Admin"
                },
                buttonTag = "activate_device_admin_button",
                buttonEnabled = true,
                onPrimaryClick = {
                    when {
                        lock.isFullLockdownActive -> onOpenSettings()
                        lock.isOwnerProvisioned -> {
                            if (uiState.isUnlocked) onActivateKidProofLockdown() else onRequestUnlockDialog()
                        }
                        else -> onRequestDeviceAdmin()
                    }
                }
            )
        }

        // 5. Chrome Secure DNS Setup Indicator & Anti-DoH Status
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Security,
                            contentDescription = "Chrome Secure DNS",
                            tint = MaterialTheme.colorScheme.tertiary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Chrome Secure DNS & Anti-DoH",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = if (uiState.settings.chromeSecureDnsDisabledAck) {
                                    "Verified • Local DNS bypass prevention complete"
                                } else {
                                    "Action recommended to prevent browser DNS-over-HTTPS bypass"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (uiState.settings.chromeSecureDnsDisabledAck) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    AmberWarning
                                }
                            )
                        }
                    }

                    Text(
                        text = "1. Open Chrome → Settings → Privacy & Security → Use secure DNS → turn OFF.\n2. Open Android Settings → Network → Private DNS → set to Off.\n3. In Android VPN settings for Tznius Guard, keep 'Always-on VPN' ON and 'Block connections without VPN' OFF (required for split-tunnel DNS internet).\n4. Tznius Guard automatically blocks ${DnsRuleEngine.ANTI_DOH_DOMAINS.size} DoH bootstrap hosts:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = "dns.google • cloudflare-dns.com • mozilla.cloudflare-dns.com • dns.quad9.net • doh.opendns.com",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(10.dp)
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (uiState.isUnlocked) {
                                    onChromeDnsAckChange(!uiState.settings.chromeSecureDnsDisabledAck)
                                } else {
                                    onRequestUnlockDialog()
                                }
                            }
                            .testTag("chrome_dns_ack_row"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = uiState.settings.chromeSecureDnsDisabledAck,
                            onCheckedChange = { checked ->
                                if (uiState.isUnlocked) {
                                    onChromeDnsAckChange(checked)
                                } else {
                                    onRequestUnlockDialog()
                                }
                            }
                        )
                        Text(
                            text = "I have disabled Chrome Secure DNS & Android Private DNS",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryStatPill(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 12.dp, horizontal = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                color = accent,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DiagnosticCounterTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge.copy(fontFamily = JetBrainsMonoFontFamily),
                color = accent,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun EngineControlCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isActive: Boolean,
    activeLabel: String,
    inactiveLabel: String,
    primaryButtonText: String,
    buttonTag: String,
    buttonEnabled: Boolean = true,
    onPrimaryClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (isActive) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (isActive) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                            contentDescription = null,
                            tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isActive) activeLabel else inactiveLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (isActive) {
                    OutlinedButton(
                        onClick = onPrimaryClick,
                        enabled = buttonEnabled,
                        modifier = Modifier.testTag(buttonTag)
                    ) {
                        Text(primaryButtonText)
                    }
                } else {
                    Button(
                        onClick = onPrimaryClick,
                        enabled = buttonEnabled,
                        modifier = Modifier.testTag(buttonTag)
                    ) {
                        Text(primaryButtonText)
                    }
                }
            }
        }
    }
}
