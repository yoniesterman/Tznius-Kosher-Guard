package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.browser.SafeBrowserScreen
import com.example.security.GuardDeviceAdminReceiver
import com.example.security.TamperAlertManager
import com.example.ui.GuardViewModel
import com.example.ui.components.FirstRunPasswordWizard
import com.example.ui.screens.ActivityScreen
import com.example.ui.screens.AppsScreen
import com.example.ui.screens.RulesScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.StatusScreen
import com.example.ui.theme.TzniusGuardTheme
import com.example.vpn.TzniusVpnService
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class GuardTab(
    val titleRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    STATUS(R.string.nav_status, Icons.Filled.Shield, Icons.Outlined.Shield, "nav_tab_status"),
    RULES(R.string.nav_rules, Icons.Filled.FilterList, Icons.Outlined.FilterList, "nav_tab_rules"),
    APPS(R.string.nav_apps, Icons.Filled.Apps, Icons.Outlined.Apps, "nav_tab_apps"),
    ACTIVITY(R.string.nav_activity, Icons.Filled.BarChart, Icons.Outlined.BarChart, "nav_tab_activity"),
    SETTINGS(R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings, "nav_tab_settings")
}

class MainActivity : ComponentActivity() {

    private val viewModel: GuardViewModel by viewModels()
    private val incomingBrowserUrl = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleLaunchIntent(intent)

        setContent {
            TzniusGuardTheme {
                TzniusGuardRoot(
                    viewModel = viewModel,
                    incomingBrowserUrlFlow = incomingBrowserUrl,
                    onConsumeIncomingUrl = { incomingBrowserUrl.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLaunchIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshSystemStatus()
    }

    private fun handleLaunchIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            val dataUri = intent.data?.toString()
            if (!dataUri.isNullOrBlank() && (dataUri.startsWith("http://") || dataUri.startsWith("https://"))) {
                incomingBrowserUrl.value = dataUri
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TzniusGuardRoot(
    viewModel: GuardViewModel,
    incomingBrowserUrlFlow: MutableStateFlow<String?>,
    onConsumeIncomingUrl: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val incomingUrl by incomingBrowserUrlFlow.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var activeTab by remember { mutableStateOf(GuardTab.STATUS) }
    var showUnlockDialog by remember { mutableStateOf(false) }
    var pendingSafPassphrase by remember { mutableStateOf("") }
    var isBrowserOpen by remember { mutableStateOf(false) }
    var browserOpenUrl by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(incomingUrl) {
        if (!incomingUrl.isNullOrBlank()) {
            browserOpenUrl = incomingUrl
            isBrowserOpen = true
            onConsumeIncomingUrl()
        }
    }

    // Notifications permission launcher (Android 13+)
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Service starts cleanly regardless of notification permission */ }

    // VPN consent launcher
    val vpnConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            TzniusVpnService.start(context)
        }
    }

    // Device Admin activation launcher
    val deviceAdminLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshSystemStatus()
    }

    // SAF Encrypted Backup Export launcher
    val safExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null && pendingSafPassphrase.length >= 4) {
            viewModel.exportEncryptedBackupToSaf(uri, pendingSafPassphrase) { _, _ ->
                pendingSafPassphrase = ""
            }
        }
    }

    // SAF Encrypted Backup Import launcher
    val safImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null && pendingSafPassphrase.length >= 4) {
            viewModel.restoreBackupFromSaf(uri, pendingSafPassphrase) { _, _ ->
                pendingSafPassphrase = ""
            }
        }
    }

    LaunchedEffect(uiState.statusBannerMessage) {
        val msg = uiState.statusBannerMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearBannerMessage()
        }
    }

    // Return to Status tab on system back when on a secondary tab
    BackHandler(enabled = activeTab != GuardTab.STATUS) {
        activeTab = GuardTab.STATUS
    }

    fun requestNotificationIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun launchVpnStart() {
        requestNotificationIfNeeded()
        val prepareIntent = VpnService.prepare(context)
        if (prepareIntent != null) {
            vpnConsentLauncher.launch(prepareIntent)
        } else {
            TzniusVpnService.start(context)
        }
    }

    fun openAccessibilitySettings() {
        runCatching {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            viewModel.showInfoBanner("Open Android Settings → Accessibility → Tznius Guard")
        }
    }

    fun openAppInfoSettings() {
        runCatching {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            viewModel.showInfoBanner("Open Android Settings → Apps → Tznius Guard → Allow restricted settings")
        }
    }

    // First-run password setup wizard
    if (!uiState.isLoading && !uiState.settings.isPasswordConfigured) {
        FirstRunPasswordWizard(
            onCreatePassword = { pin, cb -> viewModel.setupInitialPassword(pin, cb) }
        )
        return
    }

    // Full-screen Zero-Timer ML Kit Safe Browser
    if (isBrowserOpen) {
        SafeBrowserScreen(
            uiState = uiState,
            initialUrl = browserOpenUrl,
            onExitBrowser = {
                isBrowserOpen = false
                browserOpenUrl = null
            }
        )
        return
    }

    // Quick Unlock Modal Dialog
    if (showUnlockDialog) {
        var pinInput by remember { mutableStateOf("") }
        var pinError by remember { mutableStateOf<String?>(null) }
        val cooldown = uiState.pinCooldownRemainingSeconds

        AlertDialog(
            onDismissRequest = { showUnlockDialog = false },
            title = { Text("Unlock Admin Controls") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Enter your Admin Password or PIN to unlock settings for 10 minutes.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { pinInput = it; pinError = null },
                        enabled = cooldown <= 0L,
                        label = { Text("Password / PIN") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dialog_unlock_pin_input")
                    )
                    if (cooldown > 0L) {
                        Text(
                            text = "Brute-force cooldown active. Wait ${cooldown}s.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else if (pinError != null) {
                        Text(
                            text = pinError!!,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = cooldown <= 0L,
                    onClick = {
                        viewModel.unlockWithPassword(pinInput) { ok, err ->
                            if (ok) {
                                showUnlockDialog = false
                            } else {
                                pinError = err ?: "Incorrect password or PIN."
                            }
                        }
                    },
                    modifier = Modifier.testTag("dialog_unlock_confirm_button")
                ) {
                    Text(if (cooldown > 0L) "Locked (${cooldown}s)" else "Unlock")
                }
            },
            dismissButton = {
                TextButton(onClick = { showUnlockDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isExpanded = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.titleLarge
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                browserOpenUrl = null
                                isBrowserOpen = true
                            },
                            modifier = Modifier.testTag("topbar_safe_browser_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Public,
                                contentDescription = "Open Tznius Safe Browser",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(
                            onClick = {
                                if (uiState.isUnlocked) {
                                    viewModel.relockImmediately()
                                } else {
                                    showUnlockDialog = true
                                }
                            },
                            modifier = Modifier.testTag("topbar_lock_toggle_button")
                        ) {
                            Icon(
                                imageVector = if (uiState.isUnlocked) Icons.Filled.LockOpen else Icons.Filled.Lock,
                                contentDescription = if (uiState.isUnlocked) "Relock Immediately" else "Unlock Admin Controls",
                                tint = if (uiState.isUnlocked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            },
            bottomBar = {
                if (!isExpanded) {
                    NavigationBar(windowInsets = WindowInsets.navigationBars) {
                        GuardTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    viewModel.recordUserActivity()
                                    activeTab = tab
                                },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.titleRes)
                                    )
                                },
                                label = { Text(stringResource(tab.titleRes)) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isExpanded) {
                    NavigationRail {
                        GuardTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    viewModel.recordUserActivity()
                                    activeTab = tab
                                },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.titleRes)
                                    )
                                },
                                label = { Text(stringResource(tab.titleRes)) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 760.dp)
                    ) {
                        when (activeTab) {
                            GuardTab.STATUS -> StatusScreen(
                                uiState = uiState,
                                onToggleVpn = { enable ->
                                    if (enable) {
                                        launchVpnStart()
                                    } else {
                                        viewModel.setVpnDesiredActive(false)
                                        TzniusVpnService.stop(context)
                                    }
                                },
                                onOpenSafeBrowser = { url ->
                                    browserOpenUrl = url
                                    isBrowserOpen = true
                                },
                                onOpenAccessibilitySettings = { openAccessibilitySettings() },
                                onOpenAppInfoSettings = { openAppInfoSettings() },
                                onRequestDeviceAdmin = {
                                    deviceAdminLauncher.launch(
                                        GuardDeviceAdminReceiver.createActivateAdminIntent(context)
                                    )
                                },
                                onActivateKidProofLockdown = { viewModel.activateKidProofLockdown() },
                                onOpenSettings = { activeTab = GuardTab.SETTINGS },
                                onRequestUnlockDialog = { showUnlockDialog = true },
                                onRelockNow = { viewModel.relockImmediately() },
                                onChromeDnsAckChange = { viewModel.setChromeDnsAcknowledged(it) },
                                onNavigateToActivity = { activeTab = GuardTab.ACTIVITY },
                                onResetVisionDiagnostics = { viewModel.resetVisionDiagnostics() }
                            )

                            GuardTab.RULES -> RulesScreen(
                                uiState = uiState,
                                onUnlock = { pin, cb -> viewModel.unlockWithPassword(pin, cb) },
                                onToggleCategory = { cat, enabled -> viewModel.toggleCategory(cat, enabled) },
                                onAddDomainRule = { pat, type, action, note ->
                                    viewModel.addDomainRule(pat, type, action, note)
                                },
                                onDeleteDomainRule = { id -> viewModel.deleteDomainRule(id) },
                                onSetBrowserWhitelistOnlyMode = { viewModel.setBrowserWhitelistOnlyMode(it) },
                                onSetWhitelistAllowEssentialOs = { viewModel.setWhitelistAllowEssentialOs(it) },
                                onApplyWhitelistPresetPack = { pack -> viewModel.applyWhitelistPresetPack(pack) },
                                onOpenBackupSettings = { activeTab = GuardTab.SETTINGS }
                            )

                            GuardTab.APPS -> AppsScreen(
                                uiState = uiState,
                                onUnlock = { pin, cb -> viewModel.unlockWithPassword(pin, cb) },
                                onSetAppFilterPolicyMode = { viewModel.setAppFilterPolicyMode(it) },
                                onSetAppPolicy = { app, mode -> viewModel.setAppPolicy(app, mode) },
                                onToggleLockNewApps = { viewModel.setLockNewAppsUntilApproved(it) },
                                onUpdateWhatsAppSubToggles = { ch, st, metaAi, ph ->
                                    viewModel.updateWhatsAppSubToggles(ch, st, metaAi, ph)
                                },
                                onSetHideWhatsAppNewsOnScreen = { viewModel.setHideWhatsAppNewsOnScreen(it) },
                                onSetHideWhatsAppMuseAiOnScreen = { viewModel.setHideWhatsAppMuseAiOnScreen(it) },
                                onUpdateYouTubeSubToggles = { sh, home ->
                                    viewModel.updateYouTubeSubToggles(sh, home)
                                },
                                onRefreshApps = { viewModel.refreshInstalledApps() }
                            )

                            GuardTab.ACTIVITY -> ActivityScreen(
                                uiState = uiState,
                                onRequestUnlockDialog = { showUnlockDialog = true },
                                onSetRetentionWindow = { viewModel.setLogRetentionWindow(it) },
                                onClearLogs = { viewModel.clearAllActivityLogs() }
                            )

                            GuardTab.SETTINGS -> SettingsScreen(
                                uiState = uiState,
                                onUnlock = { pin, cb -> viewModel.unlockWithPassword(pin, cb) },
                                onRelockNow = { viewModel.relockImmediately() },
                                onChangePassword = { curr, next, cb -> viewModel.changePassword(curr, next, cb) },
                                onSetNativeHideAllImagesEnabled = { viewModel.setNativeHideAllImagesEnabled(it) },
                                onSetImageFilterEngineMode = { viewModel.setImageFilterEngineMode(it) },
                                onSetVisualFilterMode = { viewModel.setVisualFilterMode(it) },
                                onSetVisionStrictness = { viewModel.setVisionStrictness(it) },
                                onSetPatchStyle = { viewModel.setPatchStyle(it) },
                                onSetVisionAppScope = { viewModel.setVisionAppScope(it) },
                                onSetBlackoutNonJewishReligiousText = { viewModel.setBlackoutNonJewishReligiousText(it) },
                                onSetHideWhatsAppNewsOnScreen = { viewModel.setHideWhatsAppNewsOnScreen(it) },
                                onSetHideWhatsAppMuseAiOnScreen = { viewModel.setHideWhatsAppMuseAiOnScreen(it) },
                                onAddCustomOcrWord = { word -> viewModel.addCustomOcrBlackoutWord(word) },
                                onRemoveCustomOcrWord = { word -> viewModel.removeCustomOcrBlackoutWord(word) },
                                onSaveDowntimeSchedule = { en, sh, sm, eh, em, days, incTrusted ->
                                    viewModel.updateDowntimeSchedule(en, sh, sm, eh, em, days, incTrusted)
                                },
                                onOverrideDowntimeMinutes = { mins -> viewModel.overrideDowntimeForMinutes(mins) },
                                onClearDowntimeOverride = { viewModel.clearDowntimeOverride() },
                                onSaveTamperAlertConfig = { email, phone, freq, fPin, fVpn, fVis ->
                                    viewModel.updateTamperAlertConfig(email, phone, freq, fPin, fVpn, fVis)
                                },
                                onSendEmailDigest = { email ->
                                    val report = viewModel.buildParentDigestReport()
                                    val intent = TamperAlertManager.createEmailDigestIntent(
                                        email = email,
                                        subject = "Tznius Guard — Parent Tamper & Activity Digest",
                                        body = report
                                    )
                                    runCatching {
                                        context.startActivity(Intent.createChooser(intent, "Send Parent Digest via Email"))
                                    }.onFailure {
                                        clipboardManager.setText(AnnotatedString(report))
                                        viewModel.showInfoBanner("No email app found — digest copied to clipboard")
                                    }
                                },
                                onSendSmsDigest = { phone ->
                                    val smsBody = viewModel.buildParentCompactSmsDigest()
                                    val intent = TamperAlertManager.createSmsDigestIntent(
                                        phone = phone,
                                        body = smsBody
                                    )
                                    runCatching {
                                        context.startActivity(Intent.createChooser(intent, "Send Parent Digest via SMS"))
                                    }.onFailure {
                                        clipboardManager.setText(AnnotatedString(smsBody))
                                        viewModel.showInfoBanner("No SMS app found — digest copied to clipboard")
                                    }
                                },
                                onCopyDigestReport = {
                                    val report = viewModel.buildParentDigestReport()
                                    clipboardManager.setText(AnnotatedString(report))
                                    viewModel.showInfoBanner("Full parent digest copied to clipboard")
                                },
                                onSavePrivateBackup = { pass, cb -> viewModel.saveEncryptedBackupToPrivateStorage(pass, cb) },
                                onExportSafBackup = { pass ->
                                    pendingSafPassphrase = pass
                                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                                    safExportLauncher.launch("tznius_guard_backup_$stamp.tzg.json")
                                },
                                onImportSafBackup = { pass ->
                                    pendingSafPassphrase = pass
                                    safImportLauncher.launch(arrayOf("application/json", "application/octet-stream", "*/*"))
                                },
                                onRestorePrivateBackup = { path, pass, cb ->
                                    viewModel.restoreBackupFromPrivateFile(path, pass, cb)
                                },
                                onDeletePrivateBackup = { path -> viewModel.deletePrivateBackup(path) },
                                onRequestDeviceAdmin = {
                                    deviceAdminLauncher.launch(
                                        GuardDeviceAdminReceiver.createActivateAdminIntent(context)
                                    )
                                },
                                onActivateKidProofLockdown = { viewModel.activateKidProofLockdown() },
                                onPauseKidProofLockdown = { viewModel.pauseKidProofLockdownForMaintenance() },
                                onClearDeviceOwner = { viewModel.clearDeviceOwnerForUninstall() },
                                onSetLockUsbDebugging = { viewModel.setLockUsbDebugging(it) },
                                onSetLockToSafeBrowser = { viewModel.setLockToSafeBrowser(it) },
                                onOpenAccessibilitySettings = { openAccessibilitySettings() },
                                onOpenSafeBrowser = {
                                    browserOpenUrl = null
                                    isBrowserOpen = true
                                },
                                onShowCopiedMessage = { msg -> viewModel.showInfoBanner(msg) }
                            )
                        }
                    }
                }
            }
        }
    }
}
