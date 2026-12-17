package com.example.data.repository

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.example.accessibility.AccessibilityTreePolicyEngine
import com.example.backup.EncryptedBackupManager
import com.example.backup.RestoreResult
import com.example.data.local.ActivityLogEntity
import com.example.data.local.AppPolicyEntity
import com.example.data.local.CategoryPolicyEntity
import com.example.data.local.DomainRuleEntity
import com.example.data.local.TzniusDatabase
import com.example.data.model.ActivityEventType
import com.example.data.model.AppPolicyMode
import com.example.data.model.BackupFileSummary
import com.example.data.model.ContentCategory
import com.example.data.model.DomainRuleType
import com.example.data.model.ImageFilterEngineMode
import com.example.data.model.InstalledAppInfo
import com.example.data.model.RuleAction
import com.example.security.GuardDeviceAdminReceiver
import com.example.security.SecurityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class GuardRepository(
    private val context: Context,
    val database: TzniusDatabase,
    val securityManager: SecurityManager,
    val backupManager: EncryptedBackupManager
) {
    val categoriesFlow: Flow<List<CategoryPolicyEntity>> = database.categoryPolicyDao().observeAll()
    val domainRulesFlow: Flow<List<DomainRuleEntity>> = database.domainRuleDao().observeAll()
    val appPoliciesFlow: Flow<List<AppPolicyEntity>> = database.appPolicyDao().observeAll()
    val recentLogsFlow: Flow<List<ActivityLogEntity>> = database.activityLogDao().observeRecent(600)

    suspend fun ensureSeeded() {
        TzniusDatabase.seedDefaultCategories(database)
    }

    suspend fun setCategoryEnabled(category: ContentCategory, enabled: Boolean) {
        database.categoryPolicyDao().upsert(
            CategoryPolicyEntity(
                categoryId = category.id,
                enabled = enabled,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun addOrUpdateDomainRule(
        rawPattern: String,
        matchType: DomainRuleType,
        action: RuleAction,
        note: String = ""
    ) {
        val cleaned = rawPattern.trim().lowercase()
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore("/")
            .trim()
        if (cleaned.isEmpty()) return

        val normalized = when (matchType) {
            DomainRuleType.WILDCARD -> if (cleaned.startsWith("*.")) cleaned else "*.${cleaned.removePrefix(".")}"
            DomainRuleType.EXACT -> cleaned.removePrefix("*.")
            DomainRuleType.KEYWORD -> cleaned
        }

        database.domainRuleDao().upsert(
            DomainRuleEntity(
                pattern = normalized,
                matchType = matchType.name,
                action = action.name,
                note = note.trim()
            )
        )
    }

    suspend fun deleteDomainRule(id: Long) {
        database.domainRuleDao().deleteById(id)
    }

    fun resolveLauncherPackageNames(): Set<String> {
        val pm = context.packageManager
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(
                homeIntent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        return resolved.mapNotNull { it.activityInfo?.packageName?.takeIf { p -> p.isNotBlank() } }.toSet()
    }

    suspend fun loadInstalledLauncherApps(): List<InstalledAppInfo> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolved = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        val savedPolicies = database.appPolicyDao().getAllSnapshot().associateBy { it.packageName }
        val settings = securityManager.getSettingsSnapshot()
        val launcherPkgs = resolveLauncherPackageNames()
        val imePkgs = AccessibilityTreePolicyEngine.resolveActiveImePackages(context)

        resolved
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { pkg ->
                !AccessibilityTreePolicyEngine.isAutoExemptPackage(
                    packageName = pkg,
                    ownPackage = context.packageName,
                    launcherPackages = launcherPkgs,
                    includeSettings = false,
                    dynamicImePackages = imePkgs
                )
            }
            .mapNotNull { pkg ->
                val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return@mapNotNull null
                val label = pm.getApplicationLabel(appInfo).toString().ifBlank { pkg }
                val existing = savedPolicies[pkg]
                val explicitMode = existing?.let {
                    runCatching { AppPolicyMode.valueOf(it.policyMode) }.getOrNull()
                }
                val effectiveMode = AccessibilityTreePolicyEngine.resolveEffectiveAppPolicy(
                    packageName = pkg,
                    explicitPolicyMode = explicitMode,
                    appFilterPolicyMode = settings.appFilterPolicyMode,
                    ownPackage = context.packageName,
                    launcherPackages = launcherPkgs,
                    dynamicImePackages = imePkgs
                )
                val engineOverride = existing?.imageEngineOverride?.let { raw ->
                    runCatching { ImageFilterEngineMode.valueOf(raw) }.getOrNull()
                }
                InstalledAppInfo(
                    packageName = pkg,
                    label = label,
                    policyMode = effectiveMode,
                    imageEngineOverride = engineOverride,
                    hasExplicitPolicy = existing != null,
                    waBlockChannels = existing?.waBlockChannels ?: true,
                    waBlockStatus = existing?.waBlockStatus ?: true,
                    waBlockMetaAi = existing?.waBlockMetaAi ?: true,
                    waMaskProfilePhotos = existing?.waMaskProfilePhotos ?: true,
                    ytBlockShorts = existing?.ytBlockShorts ?: true,
                    ytBlockHomeFeed = existing?.ytBlockHomeFeed ?: false
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    suspend fun setAppPolicyMode(app: InstalledAppInfo, mode: AppPolicyMode) {
        database.appPolicyDao().upsert(
            AppPolicyEntity(
                packageName = app.packageName,
                appLabel = app.label,
                policyMode = mode.name,
                imageEngineOverride = app.imageEngineOverride?.name,
                waBlockChannels = app.waBlockChannels,
                waBlockStatus = app.waBlockStatus,
                waBlockMetaAi = app.waBlockMetaAi,
                waMaskProfilePhotos = app.waMaskProfilePhotos,
                ytBlockShorts = app.ytBlockShorts,
                ytBlockHomeFeed = app.ytBlockHomeFeed,
                updatedAt = System.currentTimeMillis()
            )
        )
        syncDeviceOwnerSuspensions()
    }

    suspend fun setAppImageEngineOverride(app: InstalledAppInfo, engine: ImageFilterEngineMode?) {
        database.appPolicyDao().upsert(
            AppPolicyEntity(
                packageName = app.packageName,
                appLabel = app.label,
                policyMode = app.policyMode.name,
                imageEngineOverride = engine?.name,
                waBlockChannels = app.waBlockChannels,
                waBlockStatus = app.waBlockStatus,
                waBlockMetaAi = app.waBlockMetaAi,
                waMaskProfilePhotos = app.waMaskProfilePhotos,
                ytBlockShorts = app.ytBlockShorts,
                ytBlockHomeFeed = app.ytBlockHomeFeed,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun updateAppSubToggles(
        packageName: String,
        appLabel: String,
        policyMode: AppPolicyMode,
        waBlockChannels: Boolean,
        waBlockStatus: Boolean,
        waBlockMetaAi: Boolean,
        waMaskProfilePhotos: Boolean,
        ytBlockShorts: Boolean,
        ytBlockHomeFeed: Boolean,
        imageEngineOverride: ImageFilterEngineMode? = null
    ) {
        database.appPolicyDao().upsert(
            AppPolicyEntity(
                packageName = packageName,
                appLabel = appLabel,
                policyMode = policyMode.name,
                imageEngineOverride = imageEngineOverride?.name,
                waBlockChannels = waBlockChannels,
                waBlockStatus = waBlockStatus,
                waBlockMetaAi = waBlockMetaAi,
                waMaskProfilePhotos = waMaskProfilePhotos,
                ytBlockShorts = ytBlockShorts,
                ytBlockHomeFeed = ytBlockHomeFeed,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun syncDeviceOwnerSuspensions() = withContext(Dispatchers.IO) {
        val allPolicies = database.appPolicyDao().getAllSnapshot()
        val blocked = allPolicies
            .filter { it.policyMode == AppPolicyMode.BLOCKED.name }
            .map { it.packageName }
            .toSet()
        val allManaged = allPolicies.map { it.packageName }.toSet()
        GuardDeviceAdminReceiver.syncBlockedPackagesSuspension(context, blocked, allManaged)
    }

    suspend fun logActivity(
        type: ActivityEventType,
        target: String,
        categoryOrSource: String,
        details: String,
        triggerCount: Int = 1
    ) {
        database.activityLogDao().insert(
            ActivityLogEntity(
                timestamp = System.currentTimeMillis(),
                eventType = type.name,
                target = target,
                categoryOrSource = categoryOrSource,
                details = details,
                triggerCount = triggerCount
            )
        )
    }

    suspend fun pruneExpiredLogs(): Int {
        val window = securityManager.getSettingsSnapshot().logRetentionWindow
        val cutoff = System.currentTimeMillis() - window.days * 24L * 60L * 60L * 1000L
        return database.activityLogDao().pruneOlderThan(cutoff)
    }

    suspend fun clearAllLogs() {
        database.activityLogDao().clearAll()
    }

    suspend fun saveEncryptedBackupLocally(passphrase: String): BackupFileSummary =
        backupManager.saveBackupToPrivateStorage(passphrase)

    suspend fun listPrivateBackups(): List<BackupFileSummary> =
        backupManager.listPrivateBackups()

    suspend fun deletePrivateBackup(path: String): Boolean =
        backupManager.deletePrivateBackup(path)

    suspend fun exportEncryptedBackupToUri(uri: Uri, passphrase: String) =
        backupManager.exportBackupToUri(uri, passphrase)

    suspend fun restoreFromPrivateFile(path: String, passphrase: String): RestoreResult =
        backupManager.restoreFromPrivateFile(path, passphrase)

    suspend fun restoreFromUri(uri: Uri, passphrase: String): RestoreResult =
        backupManager.restoreFromUri(uri, passphrase)
}
