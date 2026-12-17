package com.example.backup

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.example.data.local.AppPolicyEntity
import com.example.data.local.CategoryPolicyEntity
import com.example.data.local.DomainRuleEntity
import com.example.data.local.TzniusDatabase
import com.example.data.model.AppFilterPolicyMode
import com.example.data.model.BackupFileSummary
import com.example.data.model.DigestFrequency
import com.example.data.model.ImageFilterEngineMode
import com.example.data.model.PatchStyle
import com.example.data.model.RetentionWindow
import com.example.data.model.VisionAppScope
import com.example.data.model.VisionStrictness
import com.example.data.model.VisualFilterMode
import com.example.security.SecurityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class RestoreResult(
    val categoriesRestored: Int,
    val domainRulesRestored: Int,
    val appPoliciesRestored: Int,
    val exportedAtMillis: Long
)

class EncryptedBackupManager(
    private val context: Context,
    private val database: TzniusDatabase,
    private val securityManager: SecurityManager
) {

    private val privateBackupDir: File
        get() = File(context.filesDir, "encrypted_backups").apply { mkdirs() }

    suspend fun createEncryptedBackupPayload(passphrase: String): String = withContext(Dispatchers.IO) {
        require(passphrase.length >= 4) { "Passphrase must be at least 4 characters." }

        val categories = database.categoryPolicyDao().getAllSnapshot()
        val domainRules = database.domainRuleDao().getAllSnapshot()
        val appPolicies = database.appPolicyDao().getAllSnapshot()
        val settings = securityManager.getSettingsSnapshot()

        val plaintextJson = JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            put("app", "TzniusGuard")
            put("exportedAtMillis", System.currentTimeMillis())

            put("categories", JSONArray().apply {
                categories.forEach { cat ->
                    put(JSONObject().apply {
                        put("categoryId", cat.categoryId)
                        put("enabled", cat.enabled)
                        put("updatedAt", cat.updatedAt)
                    })
                }
            })

            put("domainRules", JSONArray().apply {
                domainRules.forEach { rule ->
                    put(JSONObject().apply {
                        put("pattern", rule.pattern)
                        put("matchType", rule.matchType)
                        put("action", rule.action)
                        put("note", rule.note)
                        put("createdAt", rule.createdAt)
                    })
                }
            })

            put("appPolicies", JSONArray().apply {
                appPolicies.forEach { app ->
                    put(JSONObject().apply {
                        put("packageName", app.packageName)
                        put("appLabel", app.appLabel)
                        put("policyMode", app.policyMode)
                        put("imageEngineOverride", app.imageEngineOverride ?: JSONObject.NULL)
                        put("waBlockChannels", app.waBlockChannels)
                        put("waBlockStatus", app.waBlockStatus)
                        put("waBlockMetaAi", app.waBlockMetaAi)
                        put("waMaskProfilePhotos", app.waMaskProfilePhotos)
                        put("ytBlockShorts", app.ytBlockShorts)
                        put("ytBlockHomeFeed", app.ytBlockHomeFeed)
                        put("updatedAt", app.updatedAt)
                    })
                }
            })

            put("settings", JSONObject().apply {
                put("lockNewAppsUntilApproved", settings.lockNewAppsUntilApproved)
                put("lockToSafeBrowser", settings.lockToSafeBrowser)
                put("appFilterPolicyMode", settings.appFilterPolicyMode.name)
                put("nativeHideAllImagesEnabled", settings.nativeHideAllImagesEnabled)
                put("imageFilterEngineMode", settings.imageFilterEngineMode.name)
                put("visualFilterMode", settings.visualFilterMode.name)
                put("visionStrictness", settings.visionStrictness.name)
                put("patchStyle", settings.patchStyle.name)
                put("visionAppScope", settings.visionAppScope.name)
                put("blackoutNonJewishReligiousText", settings.blackoutNonJewishReligiousText)
                put("hideWhatsAppNewsOnScreen", settings.hideWhatsAppNewsOnScreen)
                put("hideWhatsAppMuseAiOnScreen", settings.hideWhatsAppMuseAiOnScreen)
                put("customOcrBlackoutWords", JSONArray(settings.customOcrBlackoutWords.sorted()))
                put("browserWhitelistOnlyMode", settings.browserWhitelistOnlyMode)
                put("whitelistAllowEssentialOs", settings.whitelistAllowEssentialOs)
                put("tamperAlertEmail", settings.tamperAlertEmail)
                put("tamperAlertPhone", settings.tamperAlertPhone)
                put("tamperDigestFrequency", settings.tamperDigestFrequency.name)
                put("alertOnFailedPins", settings.alertOnFailedPins)
                put("alertOnVpnTamper", settings.alertOnVpnTamper)
                put("alertOnVisionTamper", settings.alertOnVisionTamper)
                put("downtimeEnabled", settings.downtimeEnabled)
                put("downtimeStartHour", settings.downtimeStartHour)
                put("downtimeStartMinute", settings.downtimeStartMinute)
                put("downtimeEndHour", settings.downtimeEndHour)
                put("downtimeEndMinute", settings.downtimeEndMinute)
                put("downtimeDays", JSONArray(settings.downtimeDays.sorted()))
                put("downtimeIncludeTrustedApps", settings.downtimeIncludeTrustedApps)
                put("logRetentionDays", settings.logRetentionWindow.days)
            })
        }

        encryptEnvelope(plaintextJson.toString(), passphrase)
    }

    suspend fun saveBackupToPrivateStorage(passphrase: String): BackupFileSummary = withContext(Dispatchers.IO) {
        val payload = createEncryptedBackupPayload(passphrase)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(privateBackupDir, "tznius_backup_$stamp.tzg.json")
        file.writeText(payload, StandardCharsets.UTF_8)
        BackupFileSummary(
            fileName = file.name,
            absolutePath = file.absolutePath,
            sizeBytes = file.length(),
            lastModifiedMillis = file.lastModified()
        )
    }

    suspend fun exportBackupToUri(uri: Uri, passphrase: String) = withContext(Dispatchers.IO) {
        val payload = createEncryptedBackupPayload(passphrase)
        context.contentResolver.openOutputStream(uri)?.use { stream ->
            stream.write(payload.toByteArray(StandardCharsets.UTF_8))
            stream.flush()
        } ?: error("Unable to open destination file for writing.")
    }

    suspend fun listPrivateBackups(): List<BackupFileSummary> = withContext(Dispatchers.IO) {
        privateBackupDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?.map {
                BackupFileSummary(
                    fileName = it.name,
                    absolutePath = it.absolutePath,
                    sizeBytes = it.length(),
                    lastModifiedMillis = it.lastModified()
                )
            }
            ?: emptyList()
    }

    suspend fun deletePrivateBackup(absolutePath: String): Boolean = withContext(Dispatchers.IO) {
        val file = File(absolutePath)
        if (file.canonicalPath.startsWith(privateBackupDir.canonicalPath) && file.exists()) {
            file.delete()
        } else {
            false
        }
    }

    suspend fun restoreFromPrivateFile(absolutePath: String, passphrase: String): RestoreResult =
        withContext(Dispatchers.IO) {
            val file = File(absolutePath)
            require(file.exists() && file.canonicalPath.startsWith(privateBackupDir.canonicalPath)) {
                "Backup file not found in private storage."
            }
            val envelopeJson = file.readText(StandardCharsets.UTF_8)
            restoreFromEncryptedPayload(envelopeJson, passphrase)
        }

    suspend fun restoreFromUri(uri: Uri, passphrase: String): RestoreResult = withContext(Dispatchers.IO) {
        val envelopeJson = context.contentResolver.openInputStream(uri)?.use { stream ->
            stream.readBytes().toString(StandardCharsets.UTF_8)
        } ?: error("Unable to read selected backup file.")
        restoreFromEncryptedPayload(envelopeJson, passphrase)
    }

    suspend fun restoreFromEncryptedPayload(envelopeJson: String, passphrase: String): RestoreResult =
        withContext(Dispatchers.IO) {
            val plaintext = decryptEnvelope(envelopeJson, passphrase)
            val root = JSONObject(plaintext)
            require(root.optString("app") == "TzniusGuard") {
                "Invalid Tznius Guard backup payload."
            }

            val exportedAt = root.optLong("exportedAtMillis", 0L)
            val categoriesArray = root.optJSONArray("categories") ?: JSONArray()
            val categories = buildList {
                for (i in 0 until categoriesArray.length()) {
                    val obj = categoriesArray.getJSONObject(i)
                    add(
                        CategoryPolicyEntity(
                            categoryId = obj.getString("categoryId"),
                            enabled = obj.getBoolean("enabled"),
                            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                        )
                    )
                }
            }

            val rulesArray = root.optJSONArray("domainRules") ?: JSONArray()
            val rules = buildList {
                for (i in 0 until rulesArray.length()) {
                    val obj = rulesArray.getJSONObject(i)
                    add(
                        DomainRuleEntity(
                            pattern = obj.getString("pattern"),
                            matchType = obj.getString("matchType"),
                            action = obj.getString("action"),
                            note = obj.optString("note", ""),
                            createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                        )
                    )
                }
            }

            val appsArray = root.optJSONArray("appPolicies") ?: JSONArray()
            val apps = buildList {
                for (i in 0 until appsArray.length()) {
                    val obj = appsArray.getJSONObject(i)
                    add(
                        AppPolicyEntity(
                            packageName = obj.getString("packageName"),
                            appLabel = obj.optString("appLabel", obj.getString("packageName")),
                            policyMode = obj.getString("policyMode"),
                            imageEngineOverride = obj.optString("imageEngineOverride", "")
                                .takeIf { it.isNotBlank() && it != "null" },
                            waBlockChannels = obj.optBoolean("waBlockChannels", true),
                            waBlockStatus = obj.optBoolean("waBlockStatus", true),
                            waBlockMetaAi = obj.optBoolean("waBlockMetaAi", true),
                            waMaskProfilePhotos = obj.optBoolean("waMaskProfilePhotos", true),
                            ytBlockShorts = obj.optBoolean("ytBlockShorts", true),
                            ytBlockHomeFeed = obj.optBoolean("ytBlockHomeFeed", false),
                            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                        )
                    )
                }
            }

            if (categories.isNotEmpty()) {
                database.categoryPolicyDao().upsertAll(categories)
            }
            database.domainRuleDao().clearAll()
            if (rules.isNotEmpty()) {
                database.domainRuleDao().upsertAll(rules)
            }
            database.appPolicyDao().clearAll()
            if (apps.isNotEmpty()) {
                database.appPolicyDao().upsertAll(apps)
            }

            root.optJSONObject("settings")?.let { s ->
                securityManager.setLockNewAppsUntilApproved(
                    s.optBoolean("lockNewAppsUntilApproved", false)
                )
                securityManager.setLockToSafeBrowser(
                    s.optBoolean("lockToSafeBrowser", false)
                )
                runCatching { AppFilterPolicyMode.valueOf(s.optString("appFilterPolicyMode")) }
                    .getOrNull()?.let { securityManager.setAppFilterPolicyMode(it) }
                securityManager.setNativeHideAllImagesEnabled(
                    s.optBoolean("nativeHideAllImagesEnabled", true)
                )
                runCatching { ImageFilterEngineMode.valueOf(s.optString("imageFilterEngineMode")) }
                    .getOrNull()?.let { securityManager.setImageFilterEngineMode(it) }
                runCatching { VisualFilterMode.valueOf(s.optString("visualFilterMode")) }
                    .getOrNull()?.let { securityManager.setVisualFilterMode(it) }
                runCatching { VisionStrictness.valueOf(s.optString("visionStrictness")) }
                    .getOrNull()?.let { securityManager.setVisionStrictness(it) }
                runCatching { PatchStyle.valueOf(s.optString("patchStyle")) }
                    .getOrNull()?.let { securityManager.setPatchStyle(it) }
                runCatching { VisionAppScope.valueOf(s.optString("visionAppScope")) }
                    .getOrNull()?.let { securityManager.setVisionAppScope(it) }
                securityManager.setBlackoutNonJewishReligiousText(
                    s.optBoolean("blackoutNonJewishReligiousText", false)
                )
                securityManager.setHideWhatsAppNewsOnScreen(
                    s.optBoolean("hideWhatsAppNewsOnScreen", true)
                )
                securityManager.setHideWhatsAppMuseAiOnScreen(
                    s.optBoolean("hideWhatsAppMuseAiOnScreen", true)
                )
                s.optJSONArray("customOcrBlackoutWords")?.let { wordsJson ->
                    val words = buildSet {
                        for (i in 0 until wordsJson.length()) {
                            val w = wordsJson.optString(i).trim()
                            if (w.isNotEmpty()) add(w)
                        }
                    }
                    securityManager.setCustomOcrBlackoutWords(words)
                }
                securityManager.setBrowserWhitelistOnlyMode(
                    s.optBoolean("browserWhitelistOnlyMode", false)
                )
                securityManager.setWhitelistAllowEssentialOs(
                    s.optBoolean("whitelistAllowEssentialOs", true)
                )
                securityManager.updateTamperAlertConfig(
                    email = s.optString("tamperAlertEmail", ""),
                    phone = s.optString("tamperAlertPhone", ""),
                    frequency = DigestFrequency.fromName(s.optString("tamperDigestFrequency")),
                    alertOnFailedPins = s.optBoolean("alertOnFailedPins", true),
                    alertOnVpnTamper = s.optBoolean("alertOnVpnTamper", true),
                    alertOnVisionTamper = s.optBoolean("alertOnVisionTamper", true)
                )
                val restoredDays = s.optJSONArray("downtimeDays")?.let { daysJson ->
                    buildSet {
                        for (i in 0 until daysJson.length()) {
                            val d = daysJson.optInt(i, -1)
                            if (d in 1..7) add(d)
                        }
                    }
                }?.takeIf { it.isNotEmpty() } ?: SecurityManager.DEFAULT_DOWNTIME_DAYS
                securityManager.updateDowntimeSchedule(
                    enabled = s.optBoolean("downtimeEnabled", false),
                    startHour = s.optInt("downtimeStartHour", 21),
                    startMinute = s.optInt("downtimeStartMinute", 0),
                    endHour = s.optInt("downtimeEndHour", 7),
                    endMinute = s.optInt("downtimeEndMinute", 0),
                    days = restoredDays,
                    includeTrustedApps = s.optBoolean("downtimeIncludeTrustedApps", false)
                )
                securityManager.setLogRetentionWindow(
                    RetentionWindow.fromDays(s.optInt("logRetentionDays", 30))
                )
            }

            RestoreResult(
                categoriesRestored = categories.size,
                domainRulesRestored = rules.size,
                appPoliciesRestored = apps.size,
                exportedAtMillis = exportedAt
            )
        }

    private fun encryptEnvelope(plaintext: String, passphrase: String): String {
        val random = SecureRandom()
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val keyBytes = SecurityManager.pbkdf2Hash(passphrase, salt, KDF_ITERATIONS)
        val secretKey = SecretKeySpec(keyBytes, "AES")

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))

        return JSONObject().apply {
            put("format", FORMAT_TAG)
            put("version", SCHEMA_VERSION)
            put("kdf", "PBKDF2WithHmacSHA256")
            put("iterations", KDF_ITERATIONS)
            put("cipher", "AES-256-GCM")
            put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
            put("ciphertext", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
        }.toString(2)
    }

    private fun decryptEnvelope(envelopeJson: String, passphrase: String): String {
        val envelope = JSONObject(envelopeJson)
        require(envelope.optString("format") == FORMAT_TAG) {
            "Unrecognized backup file format."
        }
        val iterations = envelope.optInt("iterations", KDF_ITERATIONS)
        val salt = Base64.decode(envelope.getString("salt"), Base64.NO_WRAP)
        val iv = Base64.decode(envelope.getString("iv"), Base64.NO_WRAP)
        val ciphertext = Base64.decode(envelope.getString("ciphertext"), Base64.NO_WRAP)

        val keyBytes = SecurityManager.pbkdf2Hash(passphrase, salt, iterations)
        val secretKey = SecretKeySpec(keyBytes, "AES")

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        val decrypted = try {
            cipher.doFinal(ciphertext)
        } catch (ex: Exception) {
            throw IllegalArgumentException("Incorrect backup passphrase or corrupted backup file.", ex)
        }
        return String(decrypted, StandardCharsets.UTF_8)
    }

    companion object {
        private const val FORMAT_TAG = "tznius-guard-encrypted-backup"
        private const val SCHEMA_VERSION = 1
        private const val KDF_ITERATIONS = 120_000
    }
}
