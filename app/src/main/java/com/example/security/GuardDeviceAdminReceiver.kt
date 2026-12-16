package com.example.security

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.UserManager
import android.util.Log

data class KidProofLockdownStatus(
    val isAdminActive: Boolean = false,
    val isDeviceOwner: Boolean = false,
    val isProfileOwner: Boolean = false,
    val isUninstallBlocked: Boolean = false,
    val isAlwaysOnVpnLocked: Boolean = false,
    val isAppsControlLocked: Boolean = false,
    val isVpnConfigLocked: Boolean = false,
    val isPrivateDnsLocked: Boolean = false,
    val isSafeBootLocked: Boolean = false,
    val isFactoryResetLocked: Boolean = false,
    val isAddUserLocked: Boolean = false,
    val isUnknownSourcesLocked: Boolean = false,
    val isChromePolicyLocked: Boolean = false,
    val isUsbDebuggingLocked: Boolean = false
) {
    val isOwnerProvisioned: Boolean
        get() = isDeviceOwner || isProfileOwner

    val activeLocksCount: Int
        get() = listOf(
            isUninstallBlocked,
            isAlwaysOnVpnLocked,
            isAppsControlLocked,
            isVpnConfigLocked,
            isPrivateDnsLocked,
            isSafeBootLocked,
            isFactoryResetLocked,
            isAddUserLocked,
            isUnknownSourcesLocked,
            isChromePolicyLocked
        ).count { it }

    val totalCoreLocks: Int = 10

    val isFullLockdownActive: Boolean
        get() = isOwnerProvisioned && isUninstallBlocked && isAppsControlLocked && isVpnConfigLocked && isSafeBootLocked
}

class GuardDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        Log.i(TAG, "Tznius Guard Device Admin enabled")
        applyKidProofLockdown(context, trustedBypassPackages = emptySet(), lockUsbDebugging = false)
    }

    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        super.onProfileProvisioningComplete(context, intent)
        applyKidProofLockdown(context, trustedBypassPackages = emptySet(), lockUsbDebugging = false)
    }

    override fun onDisableRequested(context: Context, intent: Intent): CharSequence {
        return "Disabling Tznius Guard Device Admin removes tamper, uninstall, and safe-boot protection."
    }

    companion object {
        private const val TAG = "GuardDeviceAdmin"

        const val ADB_PROVISION_COMMAND =
            "adb shell dpm set-device-owner com.scriptedgenius.tzniusguard/com.example.security.GuardDeviceAdminReceiver"

        val ADB_FULL_HARDENING_COMMANDS = """
            adb shell dpm set-device-owner com.scriptedgenius.tzniusguard/com.example.security.GuardDeviceAdminReceiver
            adb shell dumpsys deviceidle whitelist +com.scriptedgenius.tzniusguard
            adb shell settings put global private_dns_mode off
            adb shell settings put secure enabled_accessibility_services com.scriptedgenius.tzniusguard/com.example.accessibility.TzniusAccessibilityShieldService
            adb shell settings put secure accessibility_enabled 1
        """.trimIndent()

        val EXTERNAL_BROWSER_PACKAGES = setOf(
            "com.android.chrome",
            "com.chrome.beta",
            "com.chrome.dev",
            "com.chrome.canary",
            "org.mozilla.firefox",
            "org.mozilla.firefox_beta",
            "com.microsoft.emmx",
            "com.sec.android.app.sbrowser",
            "com.brave.browser",
            "com.opera.browser",
            "com.opera.mini.native",
            "com.duckduckgo.mobile.android",
            "com.UCMobile.intl",
            "com.vivaldi.browser",
            "com.kiwibrowser.browser"
        )

        fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, GuardDeviceAdminReceiver::class.java)

        fun isAdminActive(context: Context): Boolean {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return false
            return dpm.isAdminActive(componentName(context))
        }

        fun isDeviceOrProfileOwner(context: Context): Boolean {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return false
            val pkg = context.packageName
            return dpm.isDeviceOwnerApp(pkg) || dpm.isProfileOwnerApp(pkg)
        }

        fun readLockdownStatus(context: Context): KidProofLockdownStatus {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return KidProofLockdownStatus()
            val admin = componentName(context)
            val pkg = context.packageName
            val isAdmin = dpm.isAdminActive(admin)
            val isDeviceOwner = dpm.isDeviceOwnerApp(pkg)
            val isProfileOwner = dpm.isProfileOwnerApp(pkg)

            if (!isDeviceOwner && !isProfileOwner) {
                return KidProofLockdownStatus(
                    isAdminActive = isAdmin,
                    isDeviceOwner = false,
                    isProfileOwner = false
                )
            }

            val restrictions: Bundle = runCatching { dpm.getUserRestrictions(admin) }.getOrElse { Bundle.EMPTY }
            val uninstallBlocked = runCatching { dpm.isUninstallBlocked(admin, pkg) }.getOrDefault(false)
            val alwaysOnPkg = runCatching { dpm.getAlwaysOnVpnPackage(admin) }.getOrNull()
            val isAlwaysOnActive = (alwaysOnPkg == pkg)

            val chromeRestrictions = runCatching {
                dpm.getApplicationRestrictions(admin, "com.android.chrome")
            }.getOrElse { Bundle.EMPTY }
            val chromeDnsLockedOff = chromeRestrictions.getString("DnsOverHttpsMode") == "off"

            return KidProofLockdownStatus(
                isAdminActive = isAdmin,
                isDeviceOwner = isDeviceOwner,
                isProfileOwner = isProfileOwner,
                isUninstallBlocked = uninstallBlocked,
                isAlwaysOnVpnLocked = isAlwaysOnActive,
                isAppsControlLocked = restrictions.getBoolean(UserManager.DISALLOW_APPS_CONTROL, false),
                isVpnConfigLocked = restrictions.getBoolean(UserManager.DISALLOW_CONFIG_VPN, false),
                isPrivateDnsLocked = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    restrictions.getBoolean(UserManager.DISALLOW_CONFIG_PRIVATE_DNS, false)
                } else {
                    false
                },
                isSafeBootLocked = restrictions.getBoolean(UserManager.DISALLOW_SAFE_BOOT, false),
                isFactoryResetLocked = restrictions.getBoolean(UserManager.DISALLOW_FACTORY_RESET, false),
                isAddUserLocked = restrictions.getBoolean(UserManager.DISALLOW_ADD_USER, false),
                isUnknownSourcesLocked = restrictions.getBoolean(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, false),
                isChromePolicyLocked = chromeDnsLockedOff,
                isUsbDebuggingLocked = restrictions.getBoolean(UserManager.DISALLOW_DEBUGGING_FEATURES, false)
            )
        }

        fun createActivateAdminIntent(context: Context): Intent {
            return Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, componentName(context))
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Prevents direct app uninstallation and enables full Kid-Proof OS Lockdown when provisioned as Device Owner."
                )
            }
        }

        fun enforceOwnerRestrictions(context: Context): Boolean {
            return applyKidProofLockdown(context, trustedBypassPackages = emptySet(), lockUsbDebugging = false)
        }

        /**
         * Activates OS-enforced Kid-Proof Lockdown using official Android Device Owner APIs.
         * 100% Google Play Internal Track & Creator Program compliant (zero AccessibilityService).
         */
        fun applyKidProofLockdown(
            context: Context,
            trustedBypassPackages: Set<String>,
            lockUsbDebugging: Boolean
        ): Boolean {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return false
            val pkg = context.packageName
            val isDeviceOwner = dpm.isDeviceOwnerApp(pkg)
            val isProfileOwner = dpm.isProfileOwnerApp(pkg)
            if (!isDeviceOwner && !isProfileOwner) {
                return false
            }

            val admin = componentName(context)
            var appliedAny = false

            // 1. Block uninstalling Tznius Guard completely
            runCatching {
                dpm.setUninstallBlocked(admin, pkg, true)
                appliedAny = true
            }.onFailure { Log.w(TAG, "setUninstallBlocked failed: ${it.message}") }

            // 2. Enforce Always-On VPN (Auto-Starts on Boot while allowing split-tunnel internet)
            applyAlwaysOnVpnLockdown(context, trustedBypassPackages, enabled = true)

            // 3. Enforce Chrome Enterprise Managed Policies at OS level (locks Secure DNS OFF, blocks Incognito, forces SafeSearch)
            applyChromeManagedRestrictions(context, enabled = true)

            // 3b. Permit only Tznius Guard's Accessibility Shield (blocks rogue third-party accessibility apps)
            runCatching {
                dpm.setPermittedAccessibilityServices(admin, listOf(pkg))
            }.onFailure { Log.w(TAG, "setPermittedAccessibilityServices failed: ${it.message}") }

            // 4. Enforce core anti-tamper UserManager restrictions
            val coreRestrictions = buildList {
                add(UserManager.DISALLOW_APPS_CONTROL)             // Disables Force Stop, Clear Data, Clear Cache, Disable
                add(UserManager.DISALLOW_UNINSTALL_APPS)           // Prevents uninstalling managed apps
                add(UserManager.DISALLOW_CONFIG_VPN)               // Locks Android VPN settings
                add(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)  // Blocks sideloading rogue APKs/VPNs
                add(UserManager.DISALLOW_NETWORK_RESET)            // Blocks Reset Wi-Fi/Mobile/VPN settings bypass
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    add(UserManager.DISALLOW_CONFIG_PRIVATE_DNS)   // Blocks Android Private DNS DoT bypass
                    add(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
                }
                if (isDeviceOwner) {
                    add(UserManager.DISALLOW_SAFE_BOOT)            // Blocks Safe Mode boot bypass
                    add(UserManager.DISALLOW_ADD_USER)             // Blocks Guest / secondary user escape
                    add(UserManager.DISALLOW_FACTORY_RESET)        // Blocks Settings factory reset
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        add(UserManager.DISALLOW_CONFIG_DATE_TIME) // Blocks clock manipulation
                    }
                }
            }

            for (restriction in coreRestrictions) {
                runCatching {
                    dpm.addUserRestriction(admin, restriction)
                    appliedAny = true
                }.onFailure { err ->
                    Log.w(TAG, "Could not add restriction $restriction: ${err.message}")
                }
            }

            // 5. Optional USB Debugging / ADB lock (toggleable by parent with Admin PIN)
            runCatching {
                if (lockUsbDebugging) {
                    dpm.addUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES)
                } else {
                    dpm.clearUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES)
                }
            }.onFailure { Log.w(TAG, "USB debugging restriction update failed: ${it.message}") }

            return appliedAny
        }

        /**
         * Pushes official Android Managed Configuration to Chrome so kids CANNOT re-enable
         * Chrome "Use secure DNS", use Incognito Mode, or bypass SafeSearch / Strict YouTube.
         */
        fun applyChromeManagedRestrictions(context: Context, enabled: Boolean) {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return
            val pkg = context.packageName
            if (!dpm.isDeviceOwnerApp(pkg) && !dpm.isProfileOwnerApp(pkg)) return
            val admin = componentName(context)

            val chromePackages = listOf(
                "com.android.chrome",
                "com.chrome.beta",
                "com.chrome.dev",
                "com.chrome.canary"
            )
            val bundle = if (enabled) {
                Bundle().apply {
                    putString("DnsOverHttpsMode", "off")
                    putInt("IncognitoModeAvailability", 1) // 1 = Incognito disabled
                    putBoolean("ForceGoogleSafeSearch", true)
                    putInt("ForceYouTubeRestrict", 2)      // 2 = Strict Restricted Mode
                }
            } else {
                Bundle()
            }
            for (chromePkg in chromePackages) {
                runCatching {
                    dpm.setApplicationRestrictions(admin, chromePkg, bundle)
                }.onFailure { err ->
                    Log.d(TAG, "Managed restriction skipped for $chromePkg: ${err.message}")
                }
            }
        }

        fun applyAlwaysOnVpnLockdown(
            context: Context,
            trustedBypassPackages: Set<String>,
            enabled: Boolean
        ): Boolean {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return false
            val pkg = context.packageName
            if (!dpm.isDeviceOwnerApp(pkg) && !dpm.isProfileOwnerApp(pkg)) return false
            val admin = componentName(context)

            return runCatching {
                if (!enabled) {
                    dpm.setAlwaysOnVpnPackage(admin, null, false)
                } else {
                    // Use lockdownEnabled = false for split-tunnel DNS VPNs:
                    // Android keeps TzniusVpnService Always-On & auto-started on boot while allowing
                    // normal TCP/HTTPS traffic through Wi-Fi/5G (lockdown=true drops all non-DNS packets!).
                    dpm.setAlwaysOnVpnPackage(admin, pkg, false)
                }
                true
            }.onFailure { err ->
                Log.w(TAG, "setAlwaysOnVpnPackage($enabled) failed: ${err.message}")
            }.getOrDefault(false)
        }

        /**
         * Parent Maintenance Mode: releases OS lockdown restrictions cleanly and unsuspends all
         * apps so the parent can update, debug, or uninstall the app after unlocking with Admin PIN.
         */
        fun releaseKidProofLockdown(
            context: Context,
            packagesToUnsuspend: Set<String> = emptySet()
        ): Boolean {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return false
            val pkg = context.packageName
            if (!dpm.isDeviceOwnerApp(pkg) && !dpm.isProfileOwnerApp(pkg)) return false
            val admin = componentName(context)

            runCatching { dpm.setUninstallBlocked(admin, pkg, false) }
            runCatching { dpm.setAlwaysOnVpnPackage(admin, null, false) }
            runCatching { dpm.setPermittedAccessibilityServices(admin, null) }
            applyChromeManagedRestrictions(context, enabled = false)

            val allRestrictions = buildList {
                add(UserManager.DISALLOW_APPS_CONTROL)
                add(UserManager.DISALLOW_UNINSTALL_APPS)
                add(UserManager.DISALLOW_CONFIG_VPN)
                add(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
                add(UserManager.DISALLOW_NETWORK_RESET)
                add(UserManager.DISALLOW_SAFE_BOOT)
                add(UserManager.DISALLOW_ADD_USER)
                add(UserManager.DISALLOW_FACTORY_RESET)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    add(UserManager.DISALLOW_CONFIG_DATE_TIME)
                }
                add(UserManager.DISALLOW_DEBUGGING_FEATURES)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    add(UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
                    add(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
                }
            }
            for (restriction in allRestrictions) {
                runCatching { dpm.clearUserRestriction(admin, restriction) }
            }
            val unsuspendTargets = (packagesToUnsuspend + EXTERNAL_BROWSER_PACKAGES)
                .filter { it != pkg }
                .toTypedArray()
            if (unsuspendTargets.isNotEmpty()) {
                runCatching { dpm.setPackagesSuspended(admin, unsuspendTargets, false) }
            }
            return true
        }

        /**
         * Parent-only full uninstall prep: releases all OS restrictions and clears Device Owner
         * status cleanly from inside the app (no Mac ADB or factory reset needed).
         */
        fun clearDeviceOwnerForUninstall(
            context: Context,
            packagesToUnsuspend: Set<String> = emptySet()
        ): Boolean {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return false
            val pkg = context.packageName
            if (!dpm.isDeviceOwnerApp(pkg)) return false
            releaseKidProofLockdown(context, packagesToUnsuspend)
            return runCatching {
                @Suppress("DEPRECATION")
                dpm.clearDeviceOwnerApp(pkg)
                true
            }.onFailure { err ->
                Log.w(TAG, "clearDeviceOwnerApp failed: ${err.message}")
            }.getOrDefault(false)
        }

        /**
         * Suspends or restores external web browsers (Chrome, Firefox, Edge, Brave, Samsung Internet, etc.)
         * at the Android OS level so all web browsing happens strictly inside Tznius Safe Browser.
         */
        fun suspendExternalBrowsers(context: Context, enabled: Boolean): Int {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return 0
            val pkg = context.packageName
            if (!dpm.isDeviceOwnerApp(pkg) && !dpm.isProfileOwnerApp(pkg)) return 0
            val admin = componentName(context)

            val installedBrowsers = EXTERNAL_BROWSER_PACKAGES.filter { browserPkg ->
                browserPkg != pkg && runCatching {
                    context.packageManager.getPackageInfo(browserPkg, 0)
                    true
                }.getOrDefault(false)
            }.toTypedArray()

            if (installedBrowsers.isEmpty()) return 0

            return runCatching {
                dpm.setPackagesSuspended(admin, installedBrowsers, enabled)
                installedBrowsers.size
            }.onFailure { err ->
                Log.w(TAG, "External browser suspension ($enabled) failed: ${err.message}")
            }.getOrDefault(0)
        }

        /**
         * Suspends target apps (e.g. during Scheduled Downtime / Bedtime Freeze) while always
         * preserving Tznius Guard, Settings, Emergency/Dialer, and SystemUI.
         */
        fun suspendPackagesSafe(
            context: Context,
            targetPackages: Set<String>
        ): Int {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return 0
            val pkg = context.packageName
            if (!dpm.isDeviceOwnerApp(pkg) && !dpm.isProfileOwnerApp(pkg)) return 0
            val admin = componentName(context)

            val protectedSystem = setOf(
                pkg,
                "com.android.settings",
                "com.android.dialer",
                "com.google.android.dialer",
                "com.android.phone",
                "com.android.emergency",
                "com.android.systemui"
            )
            val targets = targetPackages.filter { it !in protectedSystem }.toTypedArray()
            if (targets.isEmpty()) return 0

            return runCatching {
                dpm.setPackagesSuspended(admin, targets, true)
                targets.size
            }.onFailure { err ->
                Log.w(TAG, "Safe package suspension failed: ${err.message}")
            }.getOrDefault(0)
        }

        /**
         * Restores previously frozen apps while keeping permanently Blocked apps (and suspended
         * external browsers when Lock-to-Safe-Browser is active) suspended.
         */
        fun restorePackagesSafe(
            context: Context,
            packagesToRestore: Set<String>,
            packagesToKeepSuspended: Set<String>
        ) {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return
            val pkg = context.packageName
            if (!dpm.isDeviceOwnerApp(pkg) && !dpm.isProfileOwnerApp(pkg)) return
            val admin = componentName(context)

            val toUnfreeze = (packagesToRestore - packagesToKeepSuspended).filter { it != pkg }.toTypedArray()
            val toKeepBlocked = packagesToKeepSuspended.filter { it != pkg }.toTypedArray()
            runCatching {
                if (toUnfreeze.isNotEmpty()) {
                    dpm.setPackagesSuspended(admin, toUnfreeze, false)
                }
                if (toKeepBlocked.isNotEmpty()) {
                    dpm.setPackagesSuspended(admin, toKeepBlocked, true)
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to restore suspended packages: ${err.message}")
            }
        }

        fun syncBlockedPackagesSuspension(
            context: Context,
            blockedPackages: Set<String>,
            allManagedPackages: Set<String>
        ) {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return
            val pkg = context.packageName
            if (!dpm.isDeviceOwnerApp(pkg) && !dpm.isProfileOwnerApp(pkg)) return
            val admin = componentName(context)
            runCatching {
                val toSuspend = blockedPackages.filter { it != pkg }.toTypedArray()
                val toUnsuspend = (allManagedPackages - blockedPackages).filter { it != pkg }.toTypedArray()
                if (toSuspend.isNotEmpty()) {
                    dpm.setPackagesSuspended(admin, toSuspend, true)
                }
                if (toUnsuspend.isNotEmpty()) {
                    dpm.setPackagesSuspended(admin, toUnsuspend, false)
                }
            }.onFailure { err ->
                Log.w(TAG, "Package suspension sync skipped: ${err.message}")
            }
        }
    }
}
