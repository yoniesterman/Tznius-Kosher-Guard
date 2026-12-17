package com.example.security

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.AppFilterPolicyMode
import com.example.data.model.DigestFrequency
import com.example.data.model.ImageFilterEngineMode
import com.example.data.model.PatchStyle
import com.example.data.model.RetentionWindow
import com.example.data.model.VisionAppScope
import com.example.data.model.VisionStrictness
import com.example.data.model.VisualFilterMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

private val Context.guardDataStore: DataStore<Preferences> by preferencesDataStore(name = "tznius_guard_prefs")

sealed class PinUnlockResult {
    data object Success : PinUnlockResult()
    data class Incorrect(val failedAttempts: Int) : PinUnlockResult()
    data class LockedOut(val remainingSeconds: Long) : PinUnlockResult()
}

data class GuardSettingsSnapshot(
    val isPasswordConfigured: Boolean = false,
    val vpnDesiredActive: Boolean = false,
    val visionDesiredActive: Boolean = false,
    val visualShieldNeedsResume: Boolean = false,
    val lockNewAppsUntilApproved: Boolean = false,
    val chromeSecureDnsDisabledAck: Boolean = false,
    val kidProofLockdownEnabled: Boolean = true,
    val lockUsbDebugging: Boolean = false,
    val lockToSafeBrowser: Boolean = false,
    val failedPinAttempts: Int = 0,
    val pinLockoutUntilMillis: Long = 0L,
    val appFilterPolicyMode: AppFilterPolicyMode = AppFilterPolicyMode.ALLOWLIST_DEFAULT_FILTER,
    val nativeHideAllImagesEnabled: Boolean = true,
    val imageFilterEngineMode: ImageFilterEngineMode = ImageFilterEngineMode.HIDE_PEOPLE_ONLY,
    val visualFilterMode: VisualFilterMode = VisualFilterMode.REMOVE_QUESTIONABLE_PHOTOS,
    val visionStrictness: VisionStrictness = VisionStrictness.STANDARD,
    val patchStyle: PatchStyle = PatchStyle.COLOR_MATCHED_SOLID,
    val visionAppScope: VisionAppScope = VisionAppScope.ALL_FILTERED_APPS,
    val blackoutNonJewishReligiousText: Boolean = false,
    val hideWhatsAppNewsOnScreen: Boolean = true,
    val hideWhatsAppMuseAiOnScreen: Boolean = true,
    val customOcrBlackoutWords: Set<String> = emptySet(),
    val browserWhitelistOnlyMode: Boolean = false,
    val whitelistAllowEssentialOs: Boolean = true,
    val tamperAlertEmail: String = "",
    val tamperAlertPhone: String = "",
    val tamperDigestFrequency: DigestFrequency = DigestFrequency.DAILY,
    val alertOnFailedPins: Boolean = true,
    val alertOnVpnTamper: Boolean = true,
    val alertOnVisionTamper: Boolean = true,
    val downtimeEnabled: Boolean = false,
    val downtimeStartHour: Int = 21,
    val downtimeStartMinute: Int = 0,
    val downtimeEndHour: Int = 7,
    val downtimeEndMinute: Int = 0,
    val downtimeDays: Set<Int> = SecurityManager.DEFAULT_DOWNTIME_DAYS,
    val downtimeIncludeTrustedApps: Boolean = false,
    val downtimeOverrideUntilMillis: Long = 0L,
    val logRetentionWindow: RetentionWindow = RetentionWindow.DAYS_30
)

class SecurityManager(context: Context) {

    private val dataStore = context.applicationContext.guardDataStore

    private val _isUnlocked = MutableStateFlow(false)
    val isUnlocked: StateFlow<Boolean> = _isUnlocked.asStateFlow()

    private val _lastInteractionMillis = MutableStateFlow(System.currentTimeMillis())
    val lastInteractionMillis: StateFlow<Long> = _lastInteractionMillis.asStateFlow()

    val settingsFlow: Flow<GuardSettingsSnapshot> = dataStore.data.map { prefs ->
        val parsedDays = prefs[KEY_DOWNTIME_DAYS]
            ?.mapNotNull { it.toIntOrNull() }
            ?.filter { it in 1..7 }
            ?.toSet()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_DOWNTIME_DAYS

        GuardSettingsSnapshot(
            isPasswordConfigured = !prefs[KEY_PASSWORD_HASH].isNullOrBlank(),
            vpnDesiredActive = prefs[KEY_VPN_DESIRED] ?: false,
            visionDesiredActive = prefs[KEY_VISION_DESIRED] ?: false,
            visualShieldNeedsResume = prefs[KEY_VISUAL_NEEDS_RESUME] ?: false,
            lockNewAppsUntilApproved = prefs[KEY_LOCK_NEW_APPS] ?: false,
            chromeSecureDnsDisabledAck = prefs[KEY_CHROME_DNS_ACK] ?: false,
            kidProofLockdownEnabled = prefs[KEY_KID_PROOF_LOCKDOWN] ?: true,
            lockUsbDebugging = prefs[KEY_LOCK_USB_DEBUGGING] ?: false,
            lockToSafeBrowser = prefs[KEY_LOCK_TO_SAFE_BROWSER] ?: false,
            failedPinAttempts = prefs[KEY_FAILED_PIN_ATTEMPTS] ?: 0,
            pinLockoutUntilMillis = prefs[KEY_PIN_LOCKOUT_UNTIL] ?: 0L,
            appFilterPolicyMode = prefs[KEY_APP_FILTER_POLICY_MODE]
                ?.let { runCatching { AppFilterPolicyMode.valueOf(it) }.getOrNull() }
                ?: AppFilterPolicyMode.ALLOWLIST_DEFAULT_FILTER,
            nativeHideAllImagesEnabled = prefs[KEY_NATIVE_HIDE_ALL_IMAGES] ?: true,
            imageFilterEngineMode = prefs[KEY_IMAGE_FILTER_ENGINE_MODE]
                ?.let { runCatching { ImageFilterEngineMode.valueOf(it) }.getOrNull() }
                ?: ImageFilterEngineMode.HIDE_PEOPLE_ONLY,
            visualFilterMode = prefs[KEY_VISUAL_FILTER_MODE]
                ?.let { runCatching { VisualFilterMode.valueOf(it) }.getOrNull() }
                ?: VisualFilterMode.REMOVE_QUESTIONABLE_PHOTOS,
            visionStrictness = prefs[KEY_VISION_STRICTNESS]
                ?.let { runCatching { VisionStrictness.valueOf(it) }.getOrNull() }
                ?: VisionStrictness.STANDARD,
            patchStyle = prefs[KEY_PATCH_STYLE]
                ?.let { runCatching { PatchStyle.valueOf(it) }.getOrNull() }
                ?: PatchStyle.COLOR_MATCHED_SOLID,
            visionAppScope = prefs[KEY_VISION_APP_SCOPE]
                ?.let { runCatching { VisionAppScope.valueOf(it) }.getOrNull() }
                ?: VisionAppScope.ALL_FILTERED_APPS,
            blackoutNonJewishReligiousText = prefs[KEY_BLACKOUT_NON_JEWISH_TEXT] ?: false,
            hideWhatsAppNewsOnScreen = prefs[KEY_HIDE_WHATSAPP_NEWS_ONSCREEN] ?: true,
            hideWhatsAppMuseAiOnScreen = prefs[KEY_HIDE_WHATSAPP_MUSE_AI_ONSCREEN] ?: true,
            customOcrBlackoutWords = prefs[KEY_CUSTOM_OCR_WORDS] ?: emptySet(),
            browserWhitelistOnlyMode = prefs[KEY_BROWSER_WHITELIST_ONLY] ?: false,
            whitelistAllowEssentialOs = prefs[KEY_WHITELIST_ALLOW_ESSENTIAL_OS] ?: true,
            tamperAlertEmail = prefs[KEY_TAMPER_ALERT_EMAIL] ?: "",
            tamperAlertPhone = prefs[KEY_TAMPER_ALERT_PHONE] ?: "",
            tamperDigestFrequency = DigestFrequency.fromName(prefs[KEY_TAMPER_DIGEST_FREQ]),
            alertOnFailedPins = prefs[KEY_ALERT_FAILED_PINS] ?: true,
            alertOnVpnTamper = prefs[KEY_ALERT_VPN_TAMPER] ?: true,
            alertOnVisionTamper = prefs[KEY_ALERT_VISION_TAMPER] ?: true,
            downtimeEnabled = prefs[KEY_DOWNTIME_ENABLED] ?: false,
            downtimeStartHour = (prefs[KEY_DOWNTIME_START_HOUR] ?: 21).coerceIn(0, 23),
            downtimeStartMinute = (prefs[KEY_DOWNTIME_START_MINUTE] ?: 0).coerceIn(0, 59),
            downtimeEndHour = (prefs[KEY_DOWNTIME_END_HOUR] ?: 7).coerceIn(0, 23),
            downtimeEndMinute = (prefs[KEY_DOWNTIME_END_MINUTE] ?: 0).coerceIn(0, 59),
            downtimeDays = parsedDays,
            downtimeIncludeTrustedApps = prefs[KEY_DOWNTIME_INCLUDE_TRUSTED] ?: false,
            downtimeOverrideUntilMillis = prefs[KEY_DOWNTIME_OVERRIDE_UNTIL] ?: 0L,
            logRetentionWindow = RetentionWindow.fromDays(prefs[KEY_LOG_RETENTION_DAYS] ?: 30)
        )
    }

    suspend fun getSettingsSnapshot(): GuardSettingsSnapshot = settingsFlow.first()

    suspend fun setupInitialPassword(rawPassword: String): Boolean {
        if (rawPassword.length < 4) return false
        val salt = generateSalt()
        val hash = pbkdf2Hash(rawPassword, salt)
        dataStore.edit { prefs ->
            prefs[KEY_PASSWORD_SALT] = Base64.encodeToString(salt, Base64.NO_WRAP)
            prefs[KEY_PASSWORD_HASH] = Base64.encodeToString(hash, Base64.NO_WRAP)
            prefs[KEY_FAILED_PIN_ATTEMPTS] = 0
            prefs[KEY_PIN_LOCKOUT_UNTIL] = 0L
        }
        markUnlocked()
        return true
    }

    suspend fun verifyAndUnlockDetailed(rawPassword: String): PinUnlockResult {
        val now = System.currentTimeMillis()
        val snapshot = getSettingsSnapshot()
        if (snapshot.pinLockoutUntilMillis > now) {
            val remainingSec = ((snapshot.pinLockoutUntilMillis - now) / 1000L).coerceAtLeast(1L)
            return PinUnlockResult.LockedOut(remainingSec)
        }

        val valid = verifyPassword(rawPassword)
        if (valid) {
            dataStore.edit { prefs ->
                prefs[KEY_FAILED_PIN_ATTEMPTS] = 0
                prefs[KEY_PIN_LOCKOUT_UNTIL] = 0L
            }
            markUnlocked()
            return PinUnlockResult.Success
        }

        val nextFails = snapshot.failedPinAttempts + 1
        val cooldownMs = when {
            nextFails >= 5 -> 5 * 60 * 1000L // 5 min
            nextFails == 4 -> 2 * 60 * 1000L // 2 min
            nextFails == 3 -> 30 * 1000L     // 30 sec
            else -> 0L
        }

        dataStore.edit { prefs ->
            prefs[KEY_FAILED_PIN_ATTEMPTS] = nextFails
            prefs[KEY_PIN_LOCKOUT_UNTIL] = if (cooldownMs > 0L) now + cooldownMs else 0L
        }

        return if (cooldownMs > 0L) {
            PinUnlockResult.LockedOut(cooldownMs / 1000L)
        } else {
            PinUnlockResult.Incorrect(nextFails)
        }
    }

    suspend fun verifyAndUnlock(rawPassword: String): Boolean {
        return verifyAndUnlockDetailed(rawPassword) is PinUnlockResult.Success
    }

    suspend fun verifyPassword(rawPassword: String): Boolean {
        val prefs = dataStore.data.first()
        val saltStr = prefs[KEY_PASSWORD_SALT] ?: return false
        val hashStr = prefs[KEY_PASSWORD_HASH] ?: return false
        val salt = Base64.decode(saltStr, Base64.NO_WRAP)
        val expectedHash = Base64.decode(hashStr, Base64.NO_WRAP)
        val actualHash = pbkdf2Hash(rawPassword, salt)
        return MessageDigest.isEqual(expectedHash, actualHash)
    }

    suspend fun changePassword(currentPassword: String, newPassword: String): Boolean {
        if (newPassword.length < 4) return false
        if (!verifyPassword(currentPassword)) return false
        val salt = generateSalt()
        val hash = pbkdf2Hash(newPassword, salt)
        dataStore.edit { prefs ->
            prefs[KEY_PASSWORD_SALT] = Base64.encodeToString(salt, Base64.NO_WRAP)
            prefs[KEY_PASSWORD_HASH] = Base64.encodeToString(hash, Base64.NO_WRAP)
            prefs[KEY_FAILED_PIN_ATTEMPTS] = 0
            prefs[KEY_PIN_LOCKOUT_UNTIL] = 0L
        }
        recordInteraction()
        return true
    }

    fun markUnlocked() {
        _isUnlocked.value = true
        _lastInteractionMillis.value = System.currentTimeMillis()
    }

    fun relockImmediately() {
        _isUnlocked.value = false
    }

    fun recordInteraction() {
        if (_isUnlocked.value) {
            _lastInteractionMillis.value = System.currentTimeMillis()
        }
    }

    fun checkAutoLockTimeout(nowMillis: Long = System.currentTimeMillis()): Long {
        if (!_isUnlocked.value) return 0L
        val elapsed = nowMillis - _lastInteractionMillis.value
        val remaining = AUTO_LOCK_TIMEOUT_MS - elapsed
        if (remaining <= 0L) {
            _isUnlocked.value = false
            return 0L
        }
        return remaining
    }

    suspend fun setVpnDesiredActive(active: Boolean) {
        dataStore.edit { it[KEY_VPN_DESIRED] = active }
    }

    suspend fun setVisionDesiredActive(active: Boolean) {
        dataStore.edit { it[KEY_VISION_DESIRED] = active }
    }

    suspend fun setVisualShieldNeedsResume(needsResume: Boolean) {
        dataStore.edit { it[KEY_VISUAL_NEEDS_RESUME] = needsResume }
    }

    suspend fun setLockNewAppsUntilApproved(locked: Boolean) {
        dataStore.edit { it[KEY_LOCK_NEW_APPS] = locked }
    }

    suspend fun setChromeSecureDnsDisabledAck(acknowledged: Boolean) {
        dataStore.edit { it[KEY_CHROME_DNS_ACK] = acknowledged }
    }

    suspend fun setKidProofLockdownEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_KID_PROOF_LOCKDOWN] = enabled }
    }

    suspend fun setLockUsbDebugging(locked: Boolean) {
        dataStore.edit { it[KEY_LOCK_USB_DEBUGGING] = locked }
    }

    suspend fun setLockToSafeBrowser(locked: Boolean) {
        dataStore.edit { it[KEY_LOCK_TO_SAFE_BROWSER] = locked }
    }

    suspend fun setAppFilterPolicyMode(mode: AppFilterPolicyMode) {
        dataStore.edit { it[KEY_APP_FILTER_POLICY_MODE] = mode.name }
    }

    suspend fun setNativeHideAllImagesEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_NATIVE_HIDE_ALL_IMAGES] = enabled }
    }

    suspend fun setImageFilterEngineMode(mode: ImageFilterEngineMode) {
        dataStore.edit { it[KEY_IMAGE_FILTER_ENGINE_MODE] = mode.name }
    }

    suspend fun setVisualFilterMode(mode: VisualFilterMode) {
        dataStore.edit { it[KEY_VISUAL_FILTER_MODE] = mode.name }
    }

    suspend fun setVisionStrictness(strictness: VisionStrictness) {
        dataStore.edit { it[KEY_VISION_STRICTNESS] = strictness.name }
    }

    suspend fun setPatchStyle(style: PatchStyle) {
        dataStore.edit { it[KEY_PATCH_STYLE] = style.name }
    }

    suspend fun setVisionAppScope(scope: VisionAppScope) {
        dataStore.edit { it[KEY_VISION_APP_SCOPE] = scope.name }
    }

    suspend fun setBlackoutNonJewishReligiousText(enabled: Boolean) {
        dataStore.edit { it[KEY_BLACKOUT_NON_JEWISH_TEXT] = enabled }
    }

    suspend fun setHideWhatsAppNewsOnScreen(enabled: Boolean) {
        dataStore.edit { it[KEY_HIDE_WHATSAPP_NEWS_ONSCREEN] = enabled }
    }

    suspend fun setHideWhatsAppMuseAiOnScreen(enabled: Boolean) {
        dataStore.edit { it[KEY_HIDE_WHATSAPP_MUSE_AI_ONSCREEN] = enabled }
    }

    suspend fun addCustomOcrBlackoutWord(rawWord: String): Boolean {
        val cleaned = rawWord.trim().lowercase()
        if (cleaned.length < 2) return false
        dataStore.edit { prefs ->
            val current = prefs[KEY_CUSTOM_OCR_WORDS] ?: emptySet()
            prefs[KEY_CUSTOM_OCR_WORDS] = current + cleaned
        }
        return true
    }

    suspend fun removeCustomOcrBlackoutWord(word: String) {
        val cleaned = word.trim().lowercase()
        dataStore.edit { prefs ->
            val current = prefs[KEY_CUSTOM_OCR_WORDS] ?: emptySet()
            prefs[KEY_CUSTOM_OCR_WORDS] = current - cleaned
        }
    }

    suspend fun setCustomOcrBlackoutWords(words: Set<String>) {
        val cleaned = words.map { it.trim().lowercase() }.filter { it.length >= 2 }.toSet()
        dataStore.edit { it[KEY_CUSTOM_OCR_WORDS] = cleaned }
    }

    suspend fun setBrowserWhitelistOnlyMode(enabled: Boolean) {
        dataStore.edit { it[KEY_BROWSER_WHITELIST_ONLY] = enabled }
    }

    suspend fun setWhitelistAllowEssentialOs(enabled: Boolean) {
        dataStore.edit { it[KEY_WHITELIST_ALLOW_ESSENTIAL_OS] = enabled }
    }

    suspend fun updateTamperAlertConfig(
        email: String,
        phone: String,
        frequency: DigestFrequency,
        alertOnFailedPins: Boolean,
        alertOnVpnTamper: Boolean,
        alertOnVisionTamper: Boolean
    ) {
        dataStore.edit { prefs ->
            prefs[KEY_TAMPER_ALERT_EMAIL] = email.trim()
            prefs[KEY_TAMPER_ALERT_PHONE] = phone.trim()
            prefs[KEY_TAMPER_DIGEST_FREQ] = frequency.name
            prefs[KEY_ALERT_FAILED_PINS] = alertOnFailedPins
            prefs[KEY_ALERT_VPN_TAMPER] = alertOnVpnTamper
            prefs[KEY_ALERT_VISION_TAMPER] = alertOnVisionTamper
        }
    }

    suspend fun updateDowntimeSchedule(
        enabled: Boolean,
        startHour: Int,
        startMinute: Int,
        endHour: Int,
        endMinute: Int,
        days: Set<Int>,
        includeTrustedApps: Boolean
    ) {
        val validDays = days.filter { it in 1..7 }.ifEmpty { DEFAULT_DOWNTIME_DAYS.toList() }
        dataStore.edit { prefs ->
            prefs[KEY_DOWNTIME_ENABLED] = enabled
            prefs[KEY_DOWNTIME_START_HOUR] = startHour.coerceIn(0, 23)
            prefs[KEY_DOWNTIME_START_MINUTE] = startMinute.coerceIn(0, 59)
            prefs[KEY_DOWNTIME_END_HOUR] = endHour.coerceIn(0, 23)
            prefs[KEY_DOWNTIME_END_MINUTE] = endMinute.coerceIn(0, 59)
            prefs[KEY_DOWNTIME_DAYS] = validDays.map { it.toString() }.toSet()
            prefs[KEY_DOWNTIME_INCLUDE_TRUSTED] = includeTrustedApps
        }
    }

    suspend fun setDowntimeOverrideUntilMillis(untilMillis: Long) {
        dataStore.edit { it[KEY_DOWNTIME_OVERRIDE_UNTIL] = untilMillis }
    }

    suspend fun setLogRetentionWindow(window: RetentionWindow) {
        dataStore.edit { it[KEY_LOG_RETENTION_DAYS] = window.days }
    }

    companion object {
        const val AUTO_LOCK_TIMEOUT_MS = 10 * 60 * 1000L // 10 minutes
        val DEFAULT_DOWNTIME_DAYS = setOf(1, 2, 3, 4, 5, 6, 7)
        private const val PBKDF2_ITERATIONS = 120_000
        private const val HASH_KEY_LENGTH_BITS = 256

        private val KEY_PASSWORD_SALT = stringPreferencesKey("admin_password_salt")
        private val KEY_PASSWORD_HASH = stringPreferencesKey("admin_password_hash")
        private val KEY_VPN_DESIRED = booleanPreferencesKey("vpn_desired_active")
        private val KEY_VISION_DESIRED = booleanPreferencesKey("vision_desired_active")
        private val KEY_VISUAL_NEEDS_RESUME = booleanPreferencesKey("visual_shield_needs_resume")
        private val KEY_LOCK_NEW_APPS = booleanPreferencesKey("lock_new_apps_until_approved")
        private val KEY_CHROME_DNS_ACK = booleanPreferencesKey("chrome_secure_dns_disabled_ack")
        private val KEY_KID_PROOF_LOCKDOWN = booleanPreferencesKey("kid_proof_lockdown_enabled")
        private val KEY_LOCK_USB_DEBUGGING = booleanPreferencesKey("lock_usb_debugging")
        private val KEY_LOCK_TO_SAFE_BROWSER = booleanPreferencesKey("lock_to_safe_browser")
        private val KEY_FAILED_PIN_ATTEMPTS = intPreferencesKey("failed_pin_attempts")
        private val KEY_PIN_LOCKOUT_UNTIL = longPreferencesKey("pin_lockout_until_millis")
        private val KEY_APP_FILTER_POLICY_MODE = stringPreferencesKey("app_filter_policy_mode")
        private val KEY_NATIVE_HIDE_ALL_IMAGES = booleanPreferencesKey("native_hide_all_images_enabled")
        private val KEY_IMAGE_FILTER_ENGINE_MODE = stringPreferencesKey("image_filter_engine_mode")
        private val KEY_VISUAL_FILTER_MODE = stringPreferencesKey("visual_filter_mode")
        private val KEY_VISION_STRICTNESS = stringPreferencesKey("vision_strictness")
        private val KEY_PATCH_STYLE = stringPreferencesKey("vision_patch_style")
        private val KEY_VISION_APP_SCOPE = stringPreferencesKey("vision_app_scope")
        private val KEY_BLACKOUT_NON_JEWISH_TEXT = booleanPreferencesKey("blackout_non_jewish_text")
        private val KEY_HIDE_WHATSAPP_NEWS_ONSCREEN = booleanPreferencesKey("hide_whatsapp_news_onscreen")
        private val KEY_HIDE_WHATSAPP_MUSE_AI_ONSCREEN = booleanPreferencesKey("hide_whatsapp_muse_ai_onscreen")
        private val KEY_CUSTOM_OCR_WORDS = stringSetPreferencesKey("custom_ocr_blackout_words")
        private val KEY_BROWSER_WHITELIST_ONLY = booleanPreferencesKey("browser_whitelist_only_mode")
        private val KEY_WHITELIST_ALLOW_ESSENTIAL_OS = booleanPreferencesKey("whitelist_allow_essential_os")
        private val KEY_TAMPER_ALERT_EMAIL = stringPreferencesKey("tamper_alert_email")
        private val KEY_TAMPER_ALERT_PHONE = stringPreferencesKey("tamper_alert_phone")
        private val KEY_TAMPER_DIGEST_FREQ = stringPreferencesKey("tamper_digest_frequency")
        private val KEY_ALERT_FAILED_PINS = booleanPreferencesKey("alert_on_failed_pins")
        private val KEY_ALERT_VPN_TAMPER = booleanPreferencesKey("alert_on_vpn_tamper")
        private val KEY_ALERT_VISION_TAMPER = booleanPreferencesKey("alert_on_vision_tamper")
        private val KEY_DOWNTIME_ENABLED = booleanPreferencesKey("downtime_enabled")
        private val KEY_DOWNTIME_START_HOUR = intPreferencesKey("downtime_start_hour")
        private val KEY_DOWNTIME_START_MINUTE = intPreferencesKey("downtime_start_minute")
        private val KEY_DOWNTIME_END_HOUR = intPreferencesKey("downtime_end_hour")
        private val KEY_DOWNTIME_END_MINUTE = intPreferencesKey("downtime_end_minute")
        private val KEY_DOWNTIME_DAYS = stringSetPreferencesKey("downtime_days")
        private val KEY_DOWNTIME_INCLUDE_TRUSTED = booleanPreferencesKey("downtime_include_trusted")
        private val KEY_DOWNTIME_OVERRIDE_UNTIL = longPreferencesKey("downtime_override_until_millis")
        private val KEY_LOG_RETENTION_DAYS = intPreferencesKey("log_retention_days")

        private fun generateSalt(): ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }

        fun pbkdf2Hash(password: String, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): ByteArray {
            val spec = PBEKeySpec(password.toCharArray(), salt, iterations, HASH_KEY_LENGTH_BITS)
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            return factory.generateSecret(spec).encoded
        }
    }
}
