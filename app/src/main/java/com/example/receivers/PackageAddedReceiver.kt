package com.example.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.TzniusGuardApp
import com.example.data.local.AppPolicyEntity
import com.example.data.model.ActivityEventType
import com.example.data.model.AppPolicyMode
import com.example.vpn.TzniusVpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class PackageAddedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_PACKAGE_ADDED) return
        if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return

        val packageName = intent.data?.schemeSpecificPart ?: return
        if (packageName == context.packageName) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as? TzniusGuardApp ?: return@launch
                val settings = app.securityManager.getSettingsSnapshot()
                val pm = context.packageManager
                val label = runCatching {
                    val info = pm.getApplicationInfo(packageName, 0)
                    pm.getApplicationLabel(info).toString()
                }.getOrDefault(packageName)

                val defaultMode = if (settings.lockNewAppsUntilApproved) {
                    AppPolicyMode.BLOCKED
                } else {
                    AppPolicyMode.FILTERED
                }

                app.database.appPolicyDao().upsert(
                    AppPolicyEntity(
                        packageName = packageName,
                        appLabel = label,
                        policyMode = defaultMode.name
                    )
                )

                app.repository.logActivity(
                    type = ActivityEventType.APP_GUARD,
                    target = label,
                    categoryOrSource = "New-App Guard (${defaultMode.label})",
                    details = "Newly installed package $packageName assigned ${defaultMode.label}"
                )

                app.repository.syncDeviceOwnerSuspensions()
                TzniusVpnService.rebuildTunnel(context)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
