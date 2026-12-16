package com.example.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.UserManager
import android.util.Log
import com.example.TzniusGuardApp
import com.example.data.model.AppPolicyMode
import com.example.security.DowntimeScheduler
import com.example.security.GuardDeviceAdminReceiver
import com.example.vpn.TzniusVpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Silently restores all protections on reboot with ZERO screen-share prompts or interruptions:
 * 1. Re-enforces Device Owner OS locks (including Direct Boot before PIN unlock)
 * 2. Re-suspends external browsers if Lock-to-Safe-Browser is enabled
 * 3. Auto-starts the Local DNS VPN Shield silently
 * 4. Re-evaluates Scheduled Downtime / Bedtime Freeze and reschedules alarms
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != Intent.ACTION_USER_UNLOCKED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        val userManager = context.getSystemService(Context.USER_SERVICE) as? UserManager
        val isUserUnlocked = userManager?.isUserUnlocked ?: true

        // During LOCKED_BOOT_COMPLETED before screen unlock, Credential-Encrypted storage
        // (Room + DataStore) is unavailable. Safely enforce Device Owner OS locks only.
        if (!isUserUnlocked) {
            runCatching {
                if (GuardDeviceAdminReceiver.isDeviceOrProfileOwner(context)) {
                    GuardDeviceAdminReceiver.applyKidProofLockdown(
                        context = context,
                        trustedBypassPackages = emptySet(),
                        lockUsbDebugging = false
                    )
                }
            }.onFailure { err ->
                Log.w(TAG, "Direct-boot Device Owner enforcement skipped: ${err.message}")
            }
            return
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as? TzniusGuardApp ?: return@launch
                val settings = app.securityManager.getSettingsSnapshot()

                // Re-enforce full Kid-Proof Device/Profile Owner restrictions if provisioned
                if (settings.kidProofLockdownEnabled) {
                    val trustedPackages = app.database.appPolicyDao().getAllSnapshot()
                        .filter { it.policyMode == AppPolicyMode.TRUSTED_BYPASS.name }
                        .map { it.packageName }
                        .toSet()
                    GuardDeviceAdminReceiver.applyKidProofLockdown(
                        context = context,
                        trustedBypassPackages = trustedPackages,
                        lockUsbDebugging = settings.lockUsbDebugging
                    )
                    if (settings.lockToSafeBrowser) {
                        GuardDeviceAdminReceiver.suspendExternalBrowsers(context, enabled = true)
                    }
                }

                // Automatically restart DNS VPN if previously active and consent exists
                if (settings.vpnDesiredActive && VpnService.prepare(context) == null) {
                    runCatching {
                        TzniusVpnService.start(context)
                    }.onFailure { err ->
                        Log.w(TAG, "Unable to auto-start VPN on boot: ${err.message}")
                    }
                }

                // Re-evaluate Scheduled Downtime / Bedtime Freeze and reschedule alarms after reboot
                DowntimeScheduler.evaluateAndApply(context)
            } catch (e: Exception) {
                Log.w(TAG, "BootReceiver error: ${e.message}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "BootReceiver"
    }
}
