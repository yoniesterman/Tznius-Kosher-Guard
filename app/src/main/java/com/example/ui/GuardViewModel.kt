package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.TzniusGuardApp
import com.example.data.local.ActivityLogEntity
import com.example.data.local.CategoryPolicyEntity
import com.example.data.local.DomainRuleEntity
import com.example.data.model.ActivityEventType
import com.example.data.model.AppFilterPolicyMode
import com.example.data.model.AppPolicyMode
import com.example.data.model.BackupFileSummary
import com.example.data.model.ContentCategory
import com.example.data.model.DigestFrequency
import com.example.data.model.DomainRuleType
import com.example.data.model.ImageFilterEngineMode
import com.example.data.model.InstalledAppInfo
import com.example.data.model.PatchStyle
import com.example.data.model.RetentionWindow
import com.example.data.model.RuleAction
import com.example.data.model.VisionAppScope
import com.example.data.model.VisionStrictness
import com.example.data.model.VisualFilterMode
import com.example.data.model.WhitelistPresetPack
import com.example.security.DowntimeScheduler
import com.example.security.GuardDeviceAdminReceiver
import com.example.security.GuardSettingsSnapshot
import com.example.security.KidProofLockdownStatus
import com.example.accessibility.TzniusAccessibilityShieldService
import com.example.accessibility.VisionPipelineDiagnostics
import com.example.security.PinUnlockResult
import com.example.security.TamperAlertManager
import com.example.vpn.TzniusVpnService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

data class GuardUiState(
    val isLoading: Boolean = true,
    val settings: GuardSettingsSnapshot = GuardSettingsSnapshot(),
    val isUnlocked: Boolean = false,
    val autoLockRemainingSeconds: Long = 0L,
    val pinCooldownRemainingSeconds: Long = 0L,
    val isVpnActive: Boolean = false,
    val isAccessibilityShieldActive: Boolean = false,
    val activeVisualCoverCount: Int = 0,
    val isDowntimeActive: Boolean = false,
    val lockdownStatus: KidProofLockdownStatus = KidProofLockdownStatus(),
    val categories: List<CategoryPolicyEntity> = emptyList(),
    val domainRules: List<DomainRuleEntity> = emptyList(),
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val activityLogs: List<ActivityLogEntity> = emptyList(),
    val privateBackups: List<BackupFileSummary> = emptyList(),
    val visionDiagnostics: VisionPipelineDiagnostics = VisionPipelineDiagnostics(),
    val statusBannerMessage: String? = null
) {
    val isDeviceAdminActive: Boolean get() = lockdownStatus.isAdminActive
    val isDeviceOrProfileOwner: Boolean get() = lockdownStatus.isOwnerProvisioned
}

class GuardViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as TzniusGuardApp
    private val repository = app.repository
    private val security = app.securityManager

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    private val _privateBackups = MutableStateFlow<List<BackupFileSummary>>(emptyList())
    private val _autoLockRemainingSeconds = MutableStateFlow(0L)
    private val _pinCooldownRemainingSeconds = MutableStateFlow(0L)
    private val _systemPermissions = MutableStateFlow(readSystemState())
    private val _bannerMessage = MutableStateFlow<String?>(null)

    private val _uiState = MutableStateFlow(GuardUiState())
    val uiState: StateFlow<GuardUiState> = _uiState.asStateFlow()

    private data class CoreFlows(
        val settings: GuardSettingsSnapshot,
        val unlocked: Boolean,
        val vpnActive: Boolean,
        val accessibilityActive: Boolean,
        val activeCoverCount: Int
    )

    private data class DataFlows(
        val categories: List<CategoryPolicyEntity>,
        val domains: List<DomainRuleEntity>,
        val apps: List<InstalledAppInfo>,
        val logs: List<ActivityLogEntity>,
        val backups: List<BackupFileSummary>
    )

    private data class ExtrasFlows(
        val bannerMessage: String?,
        val downtimeActive: Boolean,
        val visionDiagnostics: VisionPipelineDiagnostics
    )

    init {
        viewModelScope.launch {
            repository.ensureSeeded()
            refreshInstalledApps()
            refreshPrivateBackups()
            DowntimeScheduler.evaluateAndApply(app)
        }

        // Observe Room, DataStore, and live service flows
        viewModelScope.launch {
            val coreFlow = combine(
                security.settingsFlow,
                security.isUnlocked,
                TzniusVpnService.vpnActiveFlow,
                TzniusAccessibilityShieldService.isRunningFlow,
                TzniusAccessibilityShieldService.activeMaskCountFlow
            ) { settings, unlocked, vpn, a11yActive, coverCount ->
                CoreFlows(settings, unlocked, vpn, a11yActive, coverCount)
            }

            val dataFlow = combine(
                repository.categoriesFlow,
                repository.domainRulesFlow,
                _installedApps,
                repository.recentLogsFlow,
                _privateBackups
            ) { cats, domains, apps, logs, backups ->
                DataFlows(cats, domains, apps, logs, backups)
            }

            val timersFlow = combine(_autoLockRemainingSeconds, _pinCooldownRemainingSeconds) { auto, cool ->
                auto to cool
            }

            val extrasFlow = combine(
                _bannerMessage,
                DowntimeScheduler.isDowntimeActiveFlow,
                TzniusAccessibilityShieldService.diagnosticsFlow
            ) { msg, downtime, diag ->
                ExtrasFlows(msg, downtime, diag)
            }

            combine(
                coreFlow,
                dataFlow,
                timersFlow,
                _systemPermissions,
                extrasFlow
            ) { core, data, timers, lockdownStatus, extras ->
                val (remainingSec, cooldownSec) = timers
                GuardUiState(
                    isLoading = false,
                    settings = core.settings,
                    isUnlocked = core.unlocked,
                    autoLockRemainingSeconds = remainingSec,
                    pinCooldownRemainingSeconds = cooldownSec,
                    isVpnActive = core.vpnActive,
                    isAccessibilityShieldActive = core.accessibilityActive,
                    activeVisualCoverCount = core.activeCoverCount,
                    isDowntimeActive = extras.downtimeActive,
                    lockdownStatus = lockdownStatus,
                    categories = data.categories,
                    domainRules = data.domains,
                    installedApps = data.apps,
                    activityLogs = data.logs,
                    privateBackups = data.backups,
                    visionDiagnostics = extras.visionDiagnostics,
                    statusBannerMessage = extras.bannerMessage
                )
            }.collect { newState ->
                _uiState.value = newState
            }
        }

        // 10-minute inactivity auto-lock + brute-force PIN cooldown ticker
        viewModelScope.launch {
            while (true) {
                val now = System.currentTimeMillis()
                val remainingMs = security.checkAutoLockTimeout(now)
                _autoLockRemainingSeconds.value = (remainingMs / 1000L).coerceAtLeast(0L)

                val lockoutUntil = _uiState.value.settings.pinLockoutUntilMillis
                val coolSec = if (lockoutUntil > now) ((lockoutUntil - now) / 1000L).coerceAtLeast(1L) else 0L
                _pinCooldownRemainingSeconds.value = coolSec
                delay(1000L)
            }
        }

        // Keep installed apps in sync whenever Room app_policies changes
        viewModelScope.launch {
            repository.appPoliciesFlow.collect {
                refreshInstalledApps()
            }
        }
    }

    private fun readSystemState(): KidProofLockdownStatus {
        return GuardDeviceAdminReceiver.readLockdownStatus(app)
    }

    fun refreshSystemStatus() {
        _systemPermissions.value = readSystemState()
        viewModelScope.launch {
            DowntimeScheduler.evaluateAndApply(app)
        }
    }

    fun recordUserActivity() {
        security.recordInteraction()
    }

    fun clearBannerMessage() {
        _bannerMessage.value = null
    }

    fun showInfoBanner(message: String) {
        _bannerMessage.value = message
    }

    fun resetVisionDiagnostics() {
        TzniusAccessibilityShieldService.resetDiagnostics()
        postBanner("Vision pipeline counters reset")
    }

    private fun postBanner(message: String) {
        _bannerMessage.value = message
    }

    fun setupInitialPassword(password: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = security.setupInitialPassword(password)
            if (ok) postBanner("Admin PIN configured & unlocked for 10 minutes")
            onResult(ok)
        }
    }

    fun unlockWithPassword(password: String, onResult: (Boolean, String?) -> Unit) {
        viewModelScope.launch {
            when (val res = security.verifyAndUnlockDetailed(password)) {
                is PinUnlockResult.Success -> {
                    postBanner("Admin controls unlocked")
                    onResult(true, null)
                }
                is PinUnlockResult.Incorrect -> {
                    val currentSettings = security.getSettingsSnapshot()
                    repository.logActivity(
                        type = ActivityEventType.APP_GUARD,
                        target = "Admin PIN Gate",
                        categoryOrSource = "Tamper Alert (Attempt #${res.failedAttempts})",
                        details = "Failed Admin Password/PIN entry recorded"
                    )
                    TamperAlertManager.notifyFailedPinAttempt(app, currentSettings, res.failedAttempts, 0L)
                    onResult(false, "Incorrect PIN (attempt ${res.failedAttempts} logged).")
                }
                is PinUnlockResult.LockedOut -> {
                    val currentSettings = security.getSettingsSnapshot()
                    repository.logActivity(
                        type = ActivityEventType.APP_GUARD,
                        target = "Admin PIN Gate",
                        categoryOrSource = "Brute-Force Cooldown Active",
                        details = "Unlock temporarily locked for ${res.remainingSeconds}s after repeated wrong entries"
                    )
                    TamperAlertManager.notifyFailedPinAttempt(
                        app,
                        currentSettings,
                        currentSettings.failedPinAttempts.coerceAtLeast(3),
                        res.remainingSeconds
                    )
                    onResult(false, "Too many failed attempts. Try again in ${res.remainingSeconds}s.")
                }
            }
        }
    }

    fun changePassword(current: String, next: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = security.changePassword(current, next)
            if (ok) postBanner("Admin password updated securely")
            onResult(ok)
        }
    }

    fun relockImmediately() {
        security.relockImmediately()
        _autoLockRemainingSeconds.value = 0L
        postBanner("Settings & policies locked immediately")
    }

    fun activateKidProofLockdown() {
        recordUserActivity()
        viewModelScope.launch {
            val trusted = _installedApps.value
                .filter { it.policyMode == AppPolicyMode.TRUSTED_BYPASS }
                .map { it.packageName }
                .toSet()
            val lockUsb = _uiState.value.settings.lockUsbDebugging
            val ok = GuardDeviceAdminReceiver.applyKidProofLockdown(app, trusted, lockUsb)
            if (ok && _uiState.value.settings.lockToSafeBrowser) {
                GuardDeviceAdminReceiver.suspendExternalBrowsers(app, enabled = true)
            }
            security.setKidProofLockdownEnabled(true)
            refreshSystemStatus()
            if (ok) {
                repository.logActivity(
                    type = ActivityEventType.APP_GUARD,
                    target = "Kid-Proof OS Lockdown",
                    categoryOrSource = "Device Owner Enforced",
                    details = "Activated Uninstall Block, Always-On VPN Lockdown, Force-Stop Lock & Safe-Boot Lock"
                )
                postBanner("Kid-Proof OS Lockdown activated")
            } else {
                postBanner("Provision Device Owner via ADB first to activate OS Lockdown")
            }
        }
    }

    fun pauseKidProofLockdownForMaintenance() {
        recordUserActivity()
        viewModelScope.launch {
            val allPackages = _installedApps.value.map { it.packageName }.toSet()
            val ok = GuardDeviceAdminReceiver.releaseKidProofLockdown(app, packagesToUnsuspend = allPackages)
            security.setKidProofLockdownEnabled(false)
            refreshSystemStatus()
            if (ok) {
                repository.logActivity(
                    type = ActivityEventType.APP_GUARD,
                    target = "Parent Maintenance Mode",
                    categoryOrSource = "OS Lockdown Paused",
                    details = "Parent released Device Owner locks and unfroze apps for maintenance"
                )
                postBanner("Maintenance Mode active — OS locks paused & apps unfrozen")
            }
        }
    }

    fun clearDeviceOwnerForUninstall() {
        recordUserActivity()
        viewModelScope.launch {
            val allPackages = _installedApps.value.map { it.packageName }.toSet()
            val ok = GuardDeviceAdminReceiver.clearDeviceOwnerForUninstall(app, packagesToUnsuspend = allPackages)
            security.setKidProofLockdownEnabled(false)
            refreshSystemStatus()
            if (ok) {
                postBanner("Device Owner cleared cleanly — Tznius Guard can now be uninstalled normally")
            } else {
                postBanner("Device Owner was not active or could not be cleared")
            }
        }
    }

    fun setLockUsbDebugging(locked: Boolean) {
        recordUserActivity()
        viewModelScope.launch {
            security.setLockUsbDebugging(locked)
            if (_uiState.value.lockdownStatus.isOwnerProvisioned && _uiState.value.settings.kidProofLockdownEnabled) {
                val trusted = _installedApps.value
                    .filter { it.policyMode == AppPolicyMode.TRUSTED_BYPASS }
                    .map { it.packageName }
                    .toSet()
                GuardDeviceAdminReceiver.applyKidProofLockdown(app, trusted, locked)
                refreshSystemStatus()
            }
            postBanner(if (locked) "USB Debugging / ADB locked" else "USB Debugging unlocked for parent updates")
        }
    }

    fun setLockToSafeBrowser(locked: Boolean) {
        recordUserActivity()
        viewModelScope.launch {
            security.setLockToSafeBrowser(locked)
            if (_uiState.value.lockdownStatus.isOwnerProvisioned) {
                val count = GuardDeviceAdminReceiver.suspendExternalBrowsers(app, enabled = locked)
                postBanner(
                    if (locked) "Locked browsing to Tznius Safe Browser ($count external browser(s) suspended)"
                    else "External web browsers restored"
                )
            } else {
                postBanner("Saved preference — provision Device Owner to suspend Chrome & external browsers")
            }
        }
    }

    fun setVpnDesiredActive(active: Boolean) {
        recordUserActivity()
        viewModelScope.launch {
            security.setVpnDesiredActive(active)
        }
    }

    fun setChromeDnsAcknowledged(ack: Boolean) {
        recordUserActivity()
        viewModelScope.launch {
            security.setChromeSecureDnsDisabledAck(ack)
        }
    }

    fun toggleCategory(category: ContentCategory, enabled: Boolean) {
        recordUserActivity()
        viewModelScope.launch {
            repository.setCategoryEnabled(category, enabled)
            TzniusVpnService.reloadRules(app)
        }
    }

    fun addDomainRule(pattern: String, matchType: DomainRuleType, action: RuleAction, note: String) {
        recordUserActivity()
        viewModelScope.launch {
            repository.addOrUpdateDomainRule(pattern, matchType, action, note)
            TzniusVpnService.reloadRules(app)
            postBanner("Rule saved & DNS cache reloaded")
        }
    }

    fun deleteDomainRule(id: Long) {
        recordUserActivity()
        viewModelScope.launch {
            repository.deleteDomainRule(id)
            TzniusVpnService.reloadRules(app)
        }
    }

    fun refreshInstalledApps() {
        viewModelScope.launch {
            _installedApps.value = repository.loadInstalledLauncherApps()
        }
    }

    fun setAppFilterPolicyMode(mode: AppFilterPolicyMode) {
        recordUserActivity()
        viewModelScope.launch {
            security.setAppFilterPolicyMode(mode)
            val refreshed = repository.loadInstalledLauncherApps()
            _installedApps.value = refreshed

            if (_uiState.value.lockdownStatus.isAlwaysOnVpnLocked) {
                val trusted = refreshed
                    .filter { it.policyMode == AppPolicyMode.TRUSTED_BYPASS }
                    .map { it.packageName }
                    .toSet()
                GuardDeviceAdminReceiver.applyAlwaysOnVpnLockdown(app, trusted, enabled = true)
            }

            TzniusVpnService.rebuildTunnel(app)
            postBanner("${mode.label} enabled (${refreshed.count { it.policyMode != AppPolicyMode.TRUSTED_BYPASS }} apps filtered)")
        }
    }

    fun setAppImageEngineOverride(appInfo: InstalledAppInfo, engine: ImageFilterEngineMode?) {
        recordUserActivity()
        viewModelScope.launch {
            repository.setAppImageEngineOverride(appInfo, engine)
            _installedApps.value = repository.loadInstalledLauncherApps()
            postBanner("${appInfo.label}: ${engine?.label ?: "Global Default Engine"}")
        }
    }

    fun setNativeHideAllImagesEnabled(enabled: Boolean) {
        recordUserActivity()
        viewModelScope.launch {
            security.setNativeHideAllImagesEnabled(enabled)
            postBanner(
                if (enabled) "Native App Shield: Hide All Images (Fast & Reliable) active"
                else "Native App photo hiding paused (Text & WhatsApp guards remain active)"
            )
        }
    }

    fun setImageFilterEngineMode(mode: ImageFilterEngineMode) {
        recordUserActivity()
        viewModelScope.launch {
            security.setImageFilterEngineMode(mode)
            postBanner("Safe Browser Image Engine: ${mode.label}")
        }
    }

    fun setAppPolicy(appInfo: InstalledAppInfo, mode: AppPolicyMode) {
        recordUserActivity()
        viewModelScope.launch {
            repository.setAppPolicyMode(appInfo, mode)
            val refreshed = repository.loadInstalledLauncherApps()
            _installedApps.value = refreshed

            // Sync Always-On VPN lockdown allowlist if Device Owner lockdown is active
            if (_uiState.value.lockdownStatus.isAlwaysOnVpnLocked) {
                val trusted = refreshed
                    .filter { it.policyMode == AppPolicyMode.TRUSTED_BYPASS }
                    .map { it.packageName }
                    .toSet()
                GuardDeviceAdminReceiver.applyAlwaysOnVpnLockdown(app, trusted, enabled = true)
            }

            TzniusVpnService.rebuildTunnel(app)
            postBanner("${appInfo.label} set to ${mode.label}")
        }
    }

    fun updateWhatsAppSubToggles(
        blockChannels: Boolean,
        blockStatus: Boolean,
        blockMetaAi: Boolean,
        maskProfilePhotos: Boolean
    ) {
        recordUserActivity()
        viewModelScope.launch {
            val waPackages = listOf("com.whatsapp" to "WhatsApp", "com.whatsapp.w4b" to "WhatsApp Business")
            val currentMap = _installedApps.value.associateBy { it.packageName }
            for ((pkg, fallbackLabel) in waPackages) {
                val existing = currentMap[pkg]
                repository.updateAppSubToggles(
                    packageName = pkg,
                    appLabel = existing?.label ?: fallbackLabel,
                    policyMode = existing?.policyMode ?: AppPolicyMode.FILTERED,
                    waBlockChannels = blockChannels,
                    waBlockStatus = blockStatus,
                    waBlockMetaAi = blockMetaAi,
                    waMaskProfilePhotos = maskProfilePhotos,
                    ytBlockShorts = existing?.ytBlockShorts ?: true,
                    ytBlockHomeFeed = existing?.ytBlockHomeFeed ?: false,
                    imageEngineOverride = existing?.imageEngineOverride
                )
            }
            _installedApps.value = repository.loadInstalledLauncherApps()
            TzniusVpnService.reloadRules(app)
        }
    }

    fun updateYouTubeSubToggles(
        blockShorts: Boolean,
        blockHomeFeed: Boolean
    ) {
        recordUserActivity()
        viewModelScope.launch {
            val pkg = "com.google.android.youtube"
            val existing = _installedApps.value.find { it.packageName == pkg }
            repository.updateAppSubToggles(
                packageName = pkg,
                appLabel = existing?.label ?: "YouTube",
                policyMode = existing?.policyMode ?: AppPolicyMode.FILTERED,
                waBlockChannels = existing?.waBlockChannels ?: true,
                waBlockStatus = existing?.waBlockStatus ?: true,
                waBlockMetaAi = existing?.waBlockMetaAi ?: true,
                waMaskProfilePhotos = existing?.waMaskProfilePhotos ?: true,
                ytBlockShorts = blockShorts,
                ytBlockHomeFeed = blockHomeFeed,
                imageEngineOverride = existing?.imageEngineOverride
            )
            _installedApps.value = repository.loadInstalledLauncherApps()
            TzniusVpnService.reloadRules(app)
        }
    }

    fun setLockNewAppsUntilApproved(locked: Boolean) {
        recordUserActivity()
        viewModelScope.launch {
            security.setLockNewAppsUntilApproved(locked)
        }
    }

    fun setVisualFilterMode(mode: VisualFilterMode) {
        recordUserActivity()
        viewModelScope.launch {
            security.setVisualFilterMode(mode)
            postBanner(
                when (mode) {
                    VisualFilterMode.REMOVE_QUESTIONABLE_PHOTOS ->
                        "Remove Entire Photo active — ML Kit hides questionable photos completely"
                    VisualFilterMode.SKIN_FILTERING ->
                        "Skin Masking Only active — ML Kit covers exposed body skin only"
                    VisualFilterMode.BLOCK_ALL_PHOTOS ->
                        "Hide All Photos (Ultra-Strict) active — 0ms filtering, zero photos shown"
                }
            )
        }
    }

    fun setVisionStrictness(strictness: VisionStrictness) {
        recordUserActivity()
        viewModelScope.launch {
            security.setVisionStrictness(strictness)
        }
    }

    fun setPatchStyle(style: PatchStyle) {
        recordUserActivity()
        viewModelScope.launch {
            security.setPatchStyle(style)
        }
    }

    fun setVisionAppScope(scope: VisionAppScope) {
        recordUserActivity()
        viewModelScope.launch {
            security.setVisionAppScope(scope)
        }
    }

    fun setBlackoutNonJewishReligiousText(enabled: Boolean) {
        recordUserActivity()
        viewModelScope.launch {
            security.setBlackoutNonJewishReligiousText(enabled)
            postBanner(
                if (enabled) "On-screen non-Jewish religious text blackout enabled"
                else "On-screen non-Jewish religious text blackout disabled"
            )
        }
    }

    fun setHideWhatsAppNewsOnScreen(enabled: Boolean) {
        recordUserActivity()
        viewModelScope.launch {
            security.setHideWhatsAppNewsOnScreen(enabled)
            postBanner(
                if (enabled) "WhatsApp News & Channels visual hiding enabled"
                else "WhatsApp News & Channels visual hiding disabled"
            )
        }
    }

    fun setHideWhatsAppMuseAiOnScreen(enabled: Boolean) {
        recordUserActivity()
        viewModelScope.launch {
            security.setHideWhatsAppMuseAiOnScreen(enabled)
            postBanner(
                if (enabled) "WhatsApp Muse AI visual blackout enabled"
                else "WhatsApp Muse AI visual blackout disabled"
            )
        }
    }

    fun addCustomOcrBlackoutWord(word: String) {
        recordUserActivity()
        viewModelScope.launch {
            if (security.addCustomOcrBlackoutWord(word)) {
                postBanner("Added \"${word.trim().lowercase()}\" to on-screen blackout list")
            }
        }
    }

    fun removeCustomOcrBlackoutWord(word: String) {
        recordUserActivity()
        viewModelScope.launch {
            security.removeCustomOcrBlackoutWord(word)
            postBanner("Removed \"$word\" from blackout list")
        }
    }

    fun setBrowserWhitelistOnlyMode(enabled: Boolean) {
        recordUserActivity()
        viewModelScope.launch {
            security.setBrowserWhitelistOnlyMode(enabled)
            TzniusVpnService.reloadRules(app)
            postBanner(
                if (enabled) "Browser Whitelist-Only Mode ON — only approved sites allowed"
                else "Browser Whitelist-Only Mode OFF — normal category filtering active"
            )
        }
    }

    fun setWhitelistAllowEssentialOs(enabled: Boolean) {
        recordUserActivity()
        viewModelScope.launch {
            security.setWhitelistAllowEssentialOs(enabled)
            TzniusVpnService.reloadRules(app)
            postBanner(
                if (enabled) "Essential Android OS services kept reachable in Whitelist Mode"
                else "Strict Whitelist Mode: even Android OS endpoints require Allow rules"
            )
        }
    }

    fun applyWhitelistPresetPack(pack: WhitelistPresetPack) {
        recordUserActivity()
        viewModelScope.launch {
            for ((pattern, note) in pack.domains) {
                repository.addOrUpdateDomainRule(
                    rawPattern = pattern,
                    matchType = DomainRuleType.WILDCARD,
                    action = RuleAction.ALLOW,
                    note = note
                )
            }
            TzniusVpnService.reloadRules(app)
            postBanner("Added ${pack.domains.size} approved sites from ${pack.title}")
        }
    }

    fun updateTamperAlertConfig(
        email: String,
        phone: String,
        frequency: DigestFrequency,
        alertOnFailedPins: Boolean,
        alertOnVpnTamper: Boolean,
        alertOnVisionTamper: Boolean
    ) {
        recordUserActivity()
        viewModelScope.launch {
            security.updateTamperAlertConfig(
                email = email,
                phone = phone,
                frequency = frequency,
                alertOnFailedPins = alertOnFailedPins,
                alertOnVpnTamper = alertOnVpnTamper,
                alertOnVisionTamper = alertOnVisionTamper
            )
            val updated = security.getSettingsSnapshot()
            DowntimeScheduler.scheduleDigestReminderAlarm(app, updated)
            postBanner("Parent alert preferences & ${frequency.label} schedule saved")
        }
    }

    fun buildParentDigestReport(): String {
        return TamperAlertManager.buildDigestReport(
            logs = _uiState.value.activityLogs,
            settings = _uiState.value.settings
        )
    }

    fun buildParentCompactSmsDigest(): String {
        return TamperAlertManager.buildCompactSmsDigest(
            logs = _uiState.value.activityLogs,
            settings = _uiState.value.settings
        )
    }

    fun updateDowntimeSchedule(
        enabled: Boolean,
        startHour: Int,
        startMinute: Int,
        endHour: Int,
        endMinute: Int,
        days: Set<Int>,
        includeTrustedApps: Boolean
    ) {
        recordUserActivity()
        viewModelScope.launch {
            security.updateDowntimeSchedule(
                enabled = enabled,
                startHour = startHour,
                startMinute = startMinute,
                endHour = endHour,
                endMinute = endMinute,
                days = days,
                includeTrustedApps = includeTrustedApps
            )
            val activeNow = DowntimeScheduler.evaluateAndApply(app)
            postBanner(
                when {
                    !enabled -> "Scheduled Downtime turned off"
                    activeNow -> "Downtime saved — freeze is ACTIVE now"
                    else -> "Downtime schedule saved (${DowntimeScheduler.formatTime(startHour, startMinute)} – ${DowntimeScheduler.formatTime(endHour, endMinute)})"
                }
            )
        }
    }

    fun overrideDowntimeForMinutes(minutes: Int) {
        recordUserActivity()
        viewModelScope.launch {
            val until = System.currentTimeMillis() + minutes * 60_000L
            security.setDowntimeOverrideUntilMillis(until)
            DowntimeScheduler.evaluateAndApply(app)
            postBanner("Downtime paused by parent for $minutes minutes")
        }
    }

    fun clearDowntimeOverride() {
        recordUserActivity()
        viewModelScope.launch {
            security.setDowntimeOverrideUntilMillis(0L)
            DowntimeScheduler.evaluateAndApply(app)
            postBanner("Downtime schedule resumed")
        }
    }

    fun setLogRetentionWindow(window: RetentionWindow) {
        recordUserActivity()
        viewModelScope.launch {
            security.setLogRetentionWindow(window)
            val pruned = repository.pruneExpiredLogs()
            if (pruned > 0) {
                postBanner("Retention updated to ${window.label} ($pruned expired logs pruned)")
            } else {
                postBanner("Log retention set to ${window.label}")
            }
        }
    }

    fun clearAllActivityLogs() {
        recordUserActivity()
        viewModelScope.launch {
            repository.clearAllLogs()
            postBanner("Activity logs cleared")
        }
    }

    fun refreshPrivateBackups() {
        viewModelScope.launch {
            _privateBackups.value = repository.listPrivateBackups()
        }
    }

    fun saveEncryptedBackupToPrivateStorage(passphrase: String, onDone: (Boolean, String) -> Unit) {
        recordUserActivity()
        viewModelScope.launch {
            runCatching {
                val summary = repository.saveEncryptedBackupLocally(passphrase)
                _privateBackups.value = repository.listPrivateBackups()
                summary
            }.onSuccess { summary ->
                val msg = "Encrypted backup saved: ${summary.fileName}"
                postBanner(msg)
                onDone(true, msg)
            }.onFailure { err ->
                onDone(false, err.message ?: "Failed to create encrypted backup.")
            }
        }
    }

    fun exportEncryptedBackupToSaf(uri: Uri, passphrase: String, onDone: (Boolean, String) -> Unit) {
        recordUserActivity()
        viewModelScope.launch {
            runCatching {
                repository.exportEncryptedBackupToUri(uri, passphrase)
            }.onSuccess {
                val msg = "Encrypted backup exported via SAF"
                postBanner(msg)
                onDone(true, msg)
            }.onFailure { err ->
                onDone(false, err.message ?: "Export failed.")
            }
        }
    }

    fun restoreBackupFromPrivateFile(path: String, passphrase: String, onDone: (Boolean, String) -> Unit) {
        recordUserActivity()
        viewModelScope.launch {
            runCatching {
                val res = repository.restoreFromPrivateFile(path, passphrase)
                _installedApps.value = repository.loadInstalledLauncherApps()
                repository.syncDeviceOwnerSuspensions()
                DowntimeScheduler.evaluateAndApply(app)
                TzniusVpnService.rebuildTunnel(app)
                res
            }.onSuccess { res ->
                val msg = "Restored ${res.categoriesRestored} categories, ${res.domainRulesRestored} domains, ${res.appPoliciesRestored} apps"
                postBanner(msg)
                onDone(true, msg)
            }.onFailure { err ->
                onDone(false, err.message ?: "Decryption or restore failed.")
            }
        }
    }

    fun restoreBackupFromSaf(uri: Uri, passphrase: String, onDone: (Boolean, String) -> Unit) {
        recordUserActivity()
        viewModelScope.launch {
            runCatching {
                val res = repository.restoreFromUri(uri, passphrase)
                _installedApps.value = repository.loadInstalledLauncherApps()
                repository.syncDeviceOwnerSuspensions()
                DowntimeScheduler.evaluateAndApply(app)
                TzniusVpnService.rebuildTunnel(app)
                res
            }.onSuccess { res ->
                val msg = "Restored ${res.categoriesRestored} categories, ${res.domainRulesRestored} domains, ${res.appPoliciesRestored} apps"
                postBanner(msg)
                onDone(true, msg)
            }.onFailure { err ->
                onDone(false, err.message ?: "Decryption or restore failed.")
            }
        }
    }

    fun deletePrivateBackup(path: String) {
        recordUserActivity()
        viewModelScope.launch {
            repository.deletePrivateBackup(path)
            _privateBackups.value = repository.listPrivateBackups()
            postBanner("Local backup deleted")
        }
    }
}
