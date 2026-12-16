package com.example

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.example.backup.EncryptedBackupManager
import com.example.data.local.TzniusDatabase
import com.example.data.repository.GuardRepository
import com.example.security.SecurityManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class TzniusGuardApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var database: TzniusDatabase
        private set
    lateinit var securityManager: SecurityManager
        private set
    lateinit var backupManager: EncryptedBackupManager
        private set
    lateinit var repository: GuardRepository
        private set

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()

        database = TzniusDatabase.getInstance(this)
        securityManager = SecurityManager(this)
        backupManager = EncryptedBackupManager(this, database, securityManager)
        repository = GuardRepository(this, database, securityManager, backupManager)

        appScope.launch {
            repository.ensureSeeded()
            repository.pruneExpiredLogs()
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return

        val vpnChannel = NotificationChannel(
            CHANNEL_VPN,
            getString(R.string.notif_channel_vpn_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_vpn_desc)
            setShowBadge(false)
        }

        val visionChannel = NotificationChannel(
            CHANNEL_VISION,
            getString(R.string.notif_channel_vision_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_vision_desc)
            setShowBadge(false)
        }

        val rebootChannel = NotificationChannel(
            CHANNEL_REBOOT,
            getString(R.string.notif_channel_reboot_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.notif_channel_reboot_desc)
        }

        val tamperChannel = NotificationChannel(
            CHANNEL_TAMPER,
            getString(R.string.notif_channel_tamper_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.notif_channel_tamper_desc)
        }

        nm.createNotificationChannels(listOf(vpnChannel, visionChannel, rebootChannel, tamperChannel))
    }

    companion object {
        const val CHANNEL_VPN = "tznius_vpn_channel"
        const val CHANNEL_VISION = "tznius_vision_channel"
        const val CHANNEL_REBOOT = "tznius_reboot_channel"
        const val CHANNEL_TAMPER = "tznius_tamper_channel"
    }
}
