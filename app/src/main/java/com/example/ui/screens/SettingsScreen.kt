package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.EnhancedEncryption
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.HideImage
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PersonOff
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.BackupFileSummary
import com.example.data.model.DigestFrequency
import com.example.data.model.ImageFilterEngineMode
import com.example.data.model.PatchStyle
import com.example.data.model.VisionAppScope
import com.example.data.model.VisionStrictness
import com.example.data.model.VisualFilterMode
import com.example.security.GuardDeviceAdminReceiver
import com.example.ui.GuardUiState
import com.example.ui.components.AdminLockGateCard
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.vision.ModestyClassifierEngine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(
    uiState: GuardUiState,
    onUnlock: (String, (Boolean, String?) -> Unit) -> Unit,
    onRelockNow: () -> Unit,
    onChangePassword: (String, String, (Boolean) -> Unit) -> Unit,
    onSetNativeHideAllImagesEnabled: (Boolean) -> Unit,
    onSetImageFilterEngineMode: (ImageFilterEngineMode) -> Unit,
    onSetVisualFilterMode: (VisualFilterMode) -> Unit,
    onSetVisionStrictness: (VisionStrictness) -> Unit,
    onSetPatchStyle: (PatchStyle) -> Unit,
    onSetVisionAppScope: (VisionAppScope) -> Unit,
    onSetBlackoutNonJewishReligiousText: (Boolean) -> Unit,
    onSetHideWhatsAppNewsOnScreen: (Boolean) -> Unit,
    onSetHideWhatsAppMuseAiOnScreen: (Boolean) -> Unit,
    onAddCustomOcrWord: (String) -> Unit,
    onRemoveCustomOcrWord: (String) -> Unit,
    onSaveDowntimeSchedule: (Boolean, Int, Int, Int, Int, Set<Int>, Boolean) -> Unit,
    onOverrideDowntimeMinutes: (Int) -> Unit,
    onClearDowntimeOverride: () -> Unit,
    onSaveTamperAlertConfig: (String, String, DigestFrequency, Boolean, Boolean, Boolean) -> Unit,
    onSendEmailDigest: (String) -> Unit,
    onSendSmsDigest: (String) -> Unit,
    onCopyDigestReport: () -> Unit,
    onSavePrivateBackup: (String, (Boolean, String) -> Unit) -> Unit,
    onExportSafBackup: (String) -> Unit,
    onImportSafBackup: (String) -> Unit,
    onRestorePrivateBackup: (String, String, (Boolean, String) -> Unit) -> Unit,
    onDeletePrivateBackup: (String) -> Unit,
    onRequestDeviceAdmin: () -> Unit,
    onActivateKidProofLockdown: () -> Unit,
    onPauseKidProofLockdown: () -> Unit,
    onClearDeviceOwner: () -> Unit,
    onSetLockUsbDebugging: (Boolean) -> Unit,
    onSetLockToSafeBrowser: (Boolean) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenSafeBrowser: () -> Unit,
    onShowCopiedMessage: (String) -> Unit
) {
    if (!uiState.isUnlocked) {
        AdminLockGateCard(
            title = "Vision, Backup & Security Locked",
            subtitle = "Unlock with your Admin Password to configure skin masking, Kid-Proof OS Lockdown, backups, or PIN.",
            cooldownSeconds = uiState.pinCooldownRemainingSeconds,
            onUnlock = onUnlock
        )
        return
    }

    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val classifierStatus = remember {
        val probe = ModestyClassifierEngine(context)
        val summary = probe.statusSummary
        probe.close()
        summary
    }

    var currentPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirmNewPin by remember { mutableStateOf("") }
    var passwordFeedback by remember { mutableStateOf<String?>(null) }

    var backupPassphrase by remember { mutableStateOf("") }
    var backupFeedback by remember { mutableStateOf<String?>(null) }
    var showClearOwnerDialog by remember { mutableStateOf(false) }

    val lock = uiState.lockdownStatus

    if (showClearOwnerDialog) {
        AlertDialog(
            onDismissRequest = { showClearOwnerDialog = false },
            title = { Text("Remove Device Owner?") },
            text = {
                Text(
                    "This releases all 10 OS-level anti-tamper locks and removes Device Owner status so Tznius Guard can be uninstalled cleanly without using a Mac or factory resetting. To re-enable Device Owner later, you will need to run the ADB setup command again."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearOwnerDialog = false
                        onClearDeviceOwner()
                    },
                    modifier = Modifier.testTag("confirm_clear_device_owner_button")
                ) {
                    Text("Remove Device Owner", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearOwnerDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Kid-Proof OS Lockdown (Sideload APK + Device Owner & Accessibility Shield)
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.VerifiedUser,
                            contentDescription = "Kid-Proof Lockdown",
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Kid-Proof OS Lockdown", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Uses Android Device Owner APIs to lock Always-On VPN, Accessibility Shield, Uninstall, Force Stop, and Chrome Secure DNS on sideloaded devices.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Live 9-Point OS Lock Checklist
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Live OS Lock Enforcement (${lock.activeLocksCount}/${lock.totalCoreLocks} active)",
                                style = MaterialTheme.typography.titleSmall
                            )
                            LockChecklistRow("Block App Uninstall (Play Store & Settings)", lock.isUninstallBlocked)
                            LockChecklistRow("Always-On VPN Enforced (Auto-Starts on Boot)", lock.isAlwaysOnVpnLocked)
                            LockChecklistRow("Disable Force Stop, Clear Data & Clear Cache", lock.isAppsControlLocked)
                            LockChecklistRow("Lock Android VPN Configuration", lock.isVpnConfigLocked)
                            LockChecklistRow("Lock Android Private DNS (Anti-DoT Bypass)", lock.isPrivateDnsLocked)
                            LockChecklistRow("Block Safe Mode Boot", lock.isSafeBootLocked)
                            LockChecklistRow("Block Factory Reset from Settings", lock.isFactoryResetLocked)
                            LockChecklistRow("Block Guest & Secondary Profiles", lock.isAddUserLocked)
                            LockChecklistRow("Block Sideloading Unknown APKs/VPNs", lock.isUnknownSourcesLocked)
                            LockChecklistRow("Chrome Secure DNS Locked OFF + SafeSearch & No Incognito", lock.isChromePolicyLocked)
                        }
                    }

                    if (lock.isOwnerProvisioned) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onActivateKidProofLockdown,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("settings_engage_lockdown_button")
                            ) {
                                Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Engage All Locks")
                            }
                            OutlinedButton(
                                onClick = onPauseKidProofLockdown,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("settings_maintenance_mode_button")
                            ) {
                                Icon(Icons.Filled.LockOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Maintenance")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Lock Browsing to Tznius Safe Browser", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Suspends Chrome, Firefox, Edge, Brave & Samsung Internet at the OS level so all web browsing gets ML Kit photo filtering & zero screen-share drain.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = uiState.settings.lockToSafeBrowser,
                                onCheckedChange = onSetLockToSafeBrowser,
                                modifier = Modifier.testTag("lock_to_safe_browser_switch")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Lock USB Debugging (ADB)", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Prevents computer ADB removal once setup is done. Toggle off anytime with your Admin PIN.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = uiState.settings.lockUsbDebugging,
                                onCheckedChange = onSetLockUsbDebugging,
                                modifier = Modifier.testTag("lock_usb_debugging_switch")
                            )
                        }

                        if (lock.isDeviceOwner && !lock.isFullLockdownActive) {
                            OutlinedButton(
                                onClick = { showClearOwnerDialog = true },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_clear_device_owner_button")
                            ) {
                                Text("Remove Device Owner (Allow Uninstall Without Mac)", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    } else {
                        Text(
                            text = "One-Time Parent Setup (Sideload APK + Device Owner + Accessibility):",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "1. Sideload the Tznius Guard APK onto the device.\n2. Temporarily remove Google accounts on the device (Settings → Accounts).\n3. Run these 5 ADB commands via USB to enable Device Owner, Doze whitelist, and the System-Wide Accessibility Shield automatically, then re-add the Google account:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Text(
                                    text = GuardDeviceAdminReceiver.ADB_FULL_HARDENING_COMMANDS,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = {
                                        clipboardManager.setText(AnnotatedString(GuardDeviceAdminReceiver.ADB_FULL_HARDENING_COMMANDS))
                                        onShowCopiedMessage("Full ADB hardening script copied to clipboard")
                                    },
                                    modifier = Modifier.testTag("copy_adb_owner_cmd_button")
                                ) {
                                    Icon(Icons.Filled.ContentCopy, contentDescription = "Copy ADB hardening script")
                                }
                            }
                        }
                        if (!lock.isAdminActive) {
                            OutlinedButton(
                                onClick = onRequestDeviceAdmin,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Enable Standard Device Admin (Basic Uninstall Guard)")
                            }
                        }
                    }
                }
            }
        }

        // 2. On-Device Image & Skin Masking Settings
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Visibility,
                            contentDescription = "Visual Protection",
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("System-Wide Image & Content Shield", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = if (uiState.isAccessibilityShieldActive) {
                                    "Accessibility Shield ACTIVE • Zero-lag Hide All Images on third-party apps + ML Kit inside Safe Browser"
                                } else {
                                    "Enable Accessibility Shield to cover photos in Chrome, WhatsApp, and regular apps"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Default Native App Shield: Hide All Images (Fast & Reliable)
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (uiState.settings.nativeHideAllImagesEnabled) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        },
                        border = BorderStroke(
                            width = if (uiState.settings.nativeHideAllImagesEnabled) 1.5.dp else 1.dp,
                            color = if (uiState.settings.nativeHideAllImagesEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.HideImage,
                                contentDescription = "Hide All Images",
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Hide All Images (Fast & Reliable)",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = "Default native-app shield — covers photo cards, ImageViews & WebView images (>= 72dp) in real time with zero screenshots or scroll lag. Protected by Admin PIN.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Switch(
                                checked = uiState.settings.nativeHideAllImagesEnabled,
                                onCheckedChange = onSetNativeHideAllImagesEnabled,
                                modifier = Modifier.testTag("native_hide_all_images_switch")
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onOpenAccessibilitySettings,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_open_accessibility_button")
                    ) {
                        Text(
                            if (uiState.isAccessibilityShieldActive) {
                                "Accessibility Shield Active — Open Android Settings"
                            } else {
                                "Enable System-Wide Accessibility Shield"
                            }
                        )
                    }

                    HorizontalDivider()
                    Text("Tznius Safe Browser (Optional ML Kit Pre-Render)", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Applies inside Tznius Safe Browser only — regular Android apps always use instant Hide All Images above.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ImageFilterEngineMode.entries.forEach { engine ->
                            val selected = uiState.settings.imageFilterEngineMode == engine
                            val engineIcon = when (engine) {
                                ImageFilterEngineMode.HIDE_PEOPLE_ONLY -> Icons.Filled.PersonOff
                                ImageFilterEngineMode.ON_DEVICE_CLASSIFIER -> Icons.Filled.AutoAwesome
                                ImageFilterEngineMode.SAFE_BROWSER_FIRST -> Icons.Filled.Public
                            }
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                },
                                border = BorderStroke(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    }
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = selected,
                                        role = Role.RadioButton,
                                        onClick = { onSetImageFilterEngineMode(engine) }
                                    )
                                    .testTag("engine_mode_${engine.name.lowercase()}")
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = engineIcon,
                                            contentDescription = engine.label,
                                            tint = if (selected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = engine.label,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = if (selected) {
                                                    MaterialTheme.colorScheme.onPrimaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                }
                                            )
                                            Text(
                                                text = engine.description,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (selected) {
                                                    MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                }
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Icon(
                                            imageVector = if (selected) {
                                                Icons.Filled.CheckCircle
                                            } else {
                                                Icons.Filled.RadioButtonUnchecked
                                            },
                                            contentDescription = if (selected) "Selected" else "Not selected",
                                            tint = if (selected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    if (engine == ImageFilterEngineMode.ON_DEVICE_CLASSIFIER) {
                                        Text(
                                            text = "Classifier status: $classifierStatus",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    } else if (engine == ImageFilterEngineMode.SAFE_BROWSER_FIRST && selected) {
                                        FilledTonalButton(
                                            onClick = onOpenSafeBrowser,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("settings_launch_safe_browser_button")
                                        ) {
                                            Icon(Icons.Filled.Public, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Launch Safe Browser")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Text("Safe Browser Photo Handling", style = MaterialTheme.typography.titleSmall)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        VisualFilterMode.entries.forEach { mode ->
                            val selected = uiState.settings.visualFilterMode == mode
                            val icon = when (mode) {
                                VisualFilterMode.REMOVE_QUESTIONABLE_PHOTOS -> Icons.Filled.HideImage
                                VisualFilterMode.SKIN_FILTERING -> Icons.Filled.Visibility
                                VisualFilterMode.BLOCK_ALL_PHOTOS -> Icons.Filled.Block
                            }
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                },
                                border = BorderStroke(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    }
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = selected,
                                        role = Role.RadioButton,
                                        onClick = { onSetVisualFilterMode(mode) }
                                    )
                                    .testTag("visual_mode_${mode.name.lowercase()}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = mode.label,
                                        tint = if (selected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = mode.label,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            }
                                        )
                                        Text(
                                            text = mode.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Icon(
                                        imageVector = if (selected) {
                                            Icons.Filled.CheckCircle
                                        } else {
                                            Icons.Filled.RadioButtonUnchecked
                                        },
                                        contentDescription = if (selected) "Selected" else "Not selected",
                                        tint = if (selected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }

                    Text("Strictness Sensitivity", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VisionStrictness.entries.forEach { level ->
                            FilterChip(
                                selected = uiState.settings.visionStrictness == level,
                                onClick = { onSetVisionStrictness(level) },
                                label = { Text(level.label) },
                                modifier = Modifier.testTag("strictness_${level.name.lowercase()}")
                            )
                        }
                    }

                    Text("Paint-In Patch Style", style = MaterialTheme.typography.titleSmall)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PatchStyle.entries.forEach { style ->
                            FilterChip(
                                selected = uiState.settings.patchStyle == style,
                                onClick = { onSetPatchStyle(style) },
                                label = { Text("${style.label} — ${style.description}") },
                                modifier = Modifier.testTag("patch_style_${style.name.lowercase()}")
                            )
                        }
                    }

                    Text("Active Apps Scope", style = MaterialTheme.typography.titleSmall)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        VisionAppScope.entries.forEach { scope ->
                            FilterChip(
                                selected = uiState.settings.visionAppScope == scope,
                                onClick = { onSetVisionAppScope(scope) },
                                label = { Text(scope.label) },
                                modifier = Modifier.testTag("vision_scope_${scope.name.lowercase()}")
                            )
                        }
                    }

                    HorizontalDivider()
                    Text("Native WhatsApp & System-Wide Text Protection (Zero OCR Battery)", style = MaterialTheme.typography.titleSmall)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Black Out Non-Jewish Religious Text", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "Blacks out non-Jewish religious, missionary, or occult text in Chrome, WhatsApp, regular apps & Safe Browser directly from the UI tree (preserves Jewish Torah/Halacha terms).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = uiState.settings.blackoutNonJewishReligiousText,
                            onCheckedChange = onSetBlackoutNonJewishReligiousText,
                            modifier = Modifier.testTag("blackout_non_jewish_text_switch")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Block WhatsApp Muse AI & Meta AI", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "Auto-closes Muse AI / Meta AI chats and hides Muse AI buttons directly inside the native WhatsApp app (and WhatsApp Web) while keeping normal chats fast.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = uiState.settings.hideWhatsAppMuseAiOnScreen,
                            onCheckedChange = onSetHideWhatsAppMuseAiOnScreen,
                            modifier = Modifier.testTag("settings_hide_wa_muse_ai_switch")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Block WhatsApp Channels & Updates Tab", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "Automatically redirects away from the Updates / Channels tab back to Chats inside native WhatsApp (and strips Channels in WhatsApp Web).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = uiState.settings.hideWhatsAppNewsOnScreen,
                            onCheckedChange = onSetHideWhatsAppNewsOnScreen,
                            modifier = Modifier.testTag("settings_hide_wa_news_switch")
                        )
                    }
                }
            }
        }

        // 2b. Custom On-Screen OCR Blackout Wordlist (Option 3)
        item {
            CustomOcrWordlistCard(
                words = uiState.settings.customOcrBlackoutWords,
                onAddWord = onAddCustomOcrWord,
                onRemoveWord = onRemoveCustomOcrWord
            )
        }

        // 2c. Scheduled Downtime / Bedtime Freeze (Option 2)
        item {
            ScheduledDowntimeCard(
                settings = uiState.settings,
                isDowntimeActiveNow = uiState.isDowntimeActive,
                onSaveSchedule = onSaveDowntimeSchedule,
                onOverrideDowntimeMinutes = onOverrideDowntimeMinutes,
                onClearDowntimeOverride = onClearDowntimeOverride
            )
        }

        // 2d. Parent Tamper Alerts & Email/SMS Digest (Option 1)
        item {
            ParentTamperDigestCard(
                settings = uiState.settings,
                onSaveConfig = onSaveTamperAlertConfig,
                onSendEmailDigest = onSendEmailDigest,
                onSendSmsDigest = onSendSmsDigest,
                onCopyDigestReport = onCopyDigestReport
            )
        }

        // 3. Encrypted Backup & Restore (AES-256-GCM + SAF + Private Storage)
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.EnhancedEncryption,
                            contentDescription = "Encrypted Backup",
                            tint = MaterialTheme.colorScheme.tertiary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text("Encrypted Policy Backup & Restore", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "AES-256-GCM + PBKDF2-SHA256 JSON archive of domains, categories, app rules & settings",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    OutlinedTextField(
                        value = backupPassphrase,
                        onValueChange = {
                            backupPassphrase = it
                            backupFeedback = null
                        },
                        label = { Text("Backup Encryption Passphrase (min 4 chars)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("backup_passphrase_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                if (backupPassphrase.length < 4) {
                                    backupFeedback = "Enter a passphrase of at least 4 characters."
                                } else {
                                    onSavePrivateBackup(backupPassphrase) { _, msg ->
                                        backupFeedback = msg
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("backup_save_private_button")
                        ) {
                            Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save Local")
                        }

                        FilledTonalButton(
                            onClick = {
                                if (backupPassphrase.length < 4) {
                                    backupFeedback = "Enter a passphrase before exporting via SAF."
                                } else {
                                    onExportSafBackup(backupPassphrase)
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("backup_export_saf_button")
                        ) {
                            Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Export SAF")
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            if (backupPassphrase.length < 4) {
                                backupFeedback = "Enter the backup passphrase first, then choose the encrypted file."
                            } else {
                                onImportSafBackup(backupPassphrase)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("backup_import_saf_button")
                    ) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Import & Decrypt Backup via SAF")
                    }

                    if (backupFeedback != null) {
                        Text(
                            text = backupFeedback!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    if (uiState.privateBackups.isNotEmpty()) {
                        HorizontalDivider()
                        Text(
                            text = "Private Device Backups (${uiState.privateBackups.size})",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            uiState.privateBackups.forEach { item ->
                                PrivateBackupRow(
                                    backup = item,
                                    onRestore = {
                                        if (backupPassphrase.length < 4) {
                                            backupFeedback = "Enter the passphrase above to decrypt ${item.fileName}."
                                        } else {
                                            onRestorePrivateBackup(item.absolutePath, backupPassphrase) { _, msg ->
                                                backupFeedback = msg
                                            }
                                        }
                                    },
                                    onDelete = { onDeletePrivateBackup(item.absolutePath) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Admin Security & Change Password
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
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Key,
                                contentDescription = "Admin Password",
                                tint = MaterialTheme.colorScheme.secondary
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text("Admin Security", style = MaterialTheme.typography.titleMedium)
                                val m = uiState.autoLockRemainingSeconds / 60
                                val s = uiState.autoLockRemainingSeconds % 60
                                Text(
                                    text = "Auto-locks in ${m}m ${s}s • Brute-force cooldown active",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        FilledTonalButton(
                            onClick = onRelockNow,
                            modifier = Modifier.testTag("settings_relock_button")
                        ) {
                            Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.action_relock_now))
                        }
                    }

                    HorizontalDivider()
                    Text(stringResource(R.string.action_change_password), style = MaterialTheme.typography.titleSmall)

                    OutlinedTextField(
                        value = currentPin,
                        onValueChange = { currentPin = it; passwordFeedback = null },
                        label = { Text("Current Password / PIN") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("change_pin_current_input")
                    )
                    OutlinedTextField(
                        value = newPin,
                        onValueChange = { newPin = it; passwordFeedback = null },
                        label = { Text("New Password / PIN (min 4 chars)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("change_pin_new_input")
                    )
                    OutlinedTextField(
                        value = confirmNewPin,
                        onValueChange = { confirmNewPin = it; passwordFeedback = null },
                        label = { Text("Confirm New Password / PIN") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("change_pin_confirm_input")
                    )

                    if (passwordFeedback != null) {
                        Text(
                            text = passwordFeedback!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Button(
                        onClick = {
                            when {
                                newPin.length < 4 -> passwordFeedback = "New password must be at least 4 characters."
                                newPin != confirmNewPin -> passwordFeedback = "New passwords do not match."
                                else -> onChangePassword(currentPin, newPin) { ok ->
                                    if (ok) {
                                        currentPin = ""
                                        newPin = ""
                                        confirmNewPin = ""
                                        passwordFeedback = "Admin password updated securely."
                                    } else {
                                        passwordFeedback = "Current password is incorrect."
                                    }
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("change_pin_submit_button")
                    ) {
                        Text("Update Admin Password")
                    }
                }
            }
        }
    }
}

@Composable
private fun LockChecklistRow(label: String, active: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (active) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
            contentDescription = if (active) "Active" else "Inactive",
            tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun PrivateBackupRow(
    backup: BackupFileSummary,
    onRestore: () -> Unit,
    onDelete: () -> Unit
) {
    val dateStr = remember(backup.lastModifiedMillis) {
        SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault()).format(Date(backup.lastModifiedMillis))
    }
    val kb = (backup.sizeBytes / 1024f).coerceAtLeast(0.1f)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = backup.fileName,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily)
                )
                Text(
                    text = "$dateStr • ${String.format(Locale.US, "%.1f KB", kb)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(
                onClick = onRestore,
                modifier = Modifier.testTag("restore_backup_${backup.fileName}")
            ) {
                Icon(Icons.Filled.Restore, contentDescription = "Restore backup", tint = MaterialTheme.colorScheme.primary)
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.testTag("delete_backup_${backup.fileName}")
            ) {
                Icon(Icons.Filled.Delete, contentDescription = "Delete backup", tint = MaterialTheme.colorScheme.error)
            }
        }
    }
}
