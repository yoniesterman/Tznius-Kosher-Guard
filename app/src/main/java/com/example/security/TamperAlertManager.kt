package com.example.security

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.TzniusGuardApp
import com.example.data.local.ActivityLogEntity
import com.example.data.model.ActivityEventType
import com.example.data.model.DigestFrequency
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object TamperAlertManager {

    private const val NOTIF_ID_TAMPER_BASE = 3100
    private const val NOTIF_ID_DIGEST_REMINDER = 3200

    fun notifyFailedPinAttempt(
        context: Context,
        settings: GuardSettingsSnapshot,
        failedAttempts: Int,
        lockoutSeconds: Long
    ) {
        if (!settings.alertOnFailedPins) return
        val title = if (lockoutSeconds > 0L) {
            "Admin PIN Lockout Triggered"
        } else {
            "Failed Admin PIN Attempt ($failedAttempts)"
        }
        val body = if (lockoutSeconds > 0L) {
            "$failedAttempts incorrect PIN attempts detected. Settings locked for ${lockoutSeconds}s."
        } else {
            "Someone entered an incorrect Tznius Guard Admin PIN (attempt #$failedAttempts)."
        }
        postTamperNotification(context, NOTIF_ID_TAMPER_BASE + 1, title, body)
    }

    fun notifyVpnTamper(context: Context, settings: GuardSettingsSnapshot) {
        if (!settings.alertOnVpnTamper) return
        postTamperNotification(
            context = context,
            notificationId = NOTIF_ID_TAMPER_BASE + 2,
            title = "DNS Shield Revoked Externally",
            body = "Tznius Guard's local DNS VPN was stopped outside Admin controls. Review Activity Logs."
        )
    }

    fun notifyVisionTamper(context: Context, settings: GuardSettingsSnapshot) {
        if (!settings.alertOnVisionTamper) return
        postTamperNotification(
            context = context,
            notificationId = NOTIF_ID_TAMPER_BASE + 3,
            title = "Visual Shield Stopped Externally",
            body = "Screen masking was stopped from the system bar without Admin PIN. Filtered apps were locked."
        )
    }

    fun postDigestReminderNotification(context: Context, frequency: DigestFrequency) {
        val label = when (frequency) {
            DigestFrequency.DAILY -> "Daily Parent Activity Digest Ready"
            DigestFrequency.WEEKLY -> "Weekly Parent Activity Digest Ready"
            DigestFrequency.INSTANT_ONLY -> return
        }
        postTamperNotification(
            context = context,
            notificationId = NOTIF_ID_DIGEST_REMINDER,
            title = label,
            body = "Tap to open Tznius Guard and review or email/text the tamper & filter summary."
        )
    }

    private fun postTamperNotification(
        context: Context,
        notificationId: Int,
        title: String,
        body: String
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(context, TzniusGuardApp.CHANNEL_TAMPER)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(notificationId, notification)
    }

    /**
     * Generates a complete, readable Parent Tamper & Filter Digest from recent Room activity logs.
     */
    fun buildDigestReport(
        logs: List<ActivityLogEntity>,
        settings: GuardSettingsSnapshot,
        deviceLabel: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
    ): String {
        val now = SimpleDateFormat("MMM d, yyyy h:mm a", Locale.US).format(Date())
        val dnsCount = logs.filter { it.eventType == ActivityEventType.DNS_BLOCKED.name }.sumOf { it.triggerCount }
        val shortCount = logs.filter { it.eventType == ActivityEventType.SHORT_FORM_VIDEO.name }.sumOf { it.triggerCount }
        val skinCount = logs.filter { it.eventType == ActivityEventType.SKIN_MASKED.name }.sumOf { it.triggerCount }
        val blackoutCount = logs.filter { it.eventType == ActivityEventType.CONTENT_BLACKED_OUT.name }.sumOf { it.triggerCount }
        val tamperLogs = logs.filter { it.eventType == ActivityEventType.APP_GUARD.name }

        val timeFmt = SimpleDateFormat("MMM d HH:mm", Locale.US)

        return buildString {
            appendLine("TZNIUS GUARD — PARENT ACTIVITY & TAMPER DIGEST")
            appendLine("Generated: $now")
            appendLine("Device: ${deviceLabel.ifBlank { "Android Device" }}")
            appendLine("Schedule: ${settings.tamperDigestFrequency.label}")
            appendLine("Whitelist-Only Mode: ${if (settings.browserWhitelistOnlyMode) "ON" else "OFF"}")
            appendLine("Scheduled Downtime: ${if (settings.downtimeEnabled) DowntimeScheduler.formatWindow(settings) else "OFF"}")
            appendLine()
            appendLine("--- SUMMARY (${logs.size} logged events) ---")
            appendLine("• Tamper / App Guard Alerts: ${tamperLogs.size}")
            appendLine("• DNS Sites Blocked: $dnsCount")
            appendLine("• Short-Form Video Intercepts: $shortCount")
            appendLine("• On-Device Skin Mask Triggers: $skinCount")
            appendLine("• On-Screen Text / Muse AI Blackouts: $blackoutCount")
            appendLine()
            if (tamperLogs.isNotEmpty()) {
                appendLine("--- RECENT TAMPER ALERTS ---")
                tamperLogs.take(5).forEach { log ->
                    appendLine("• [${timeFmt.format(Date(log.timestamp))}] ${log.target}: ${log.categoryOrSource} (${log.details})")
                }
                appendLine()
            }
            if (logs.isNotEmpty()) {
                appendLine("--- LATEST FILTERED EVENTS ---")
                logs.take(8).forEach { log ->
                    appendLine("• [${timeFmt.format(Date(log.timestamp))}] ${log.target} — ${log.categoryOrSource}")
                }
            } else {
                appendLine("No blocked or tamper events recorded in this period.")
            }
        }.trim()
    }

    fun buildCompactSmsDigest(
        logs: List<ActivityLogEntity>,
        settings: GuardSettingsSnapshot
    ): String {
        val tamperCount = logs.count { it.eventType == ActivityEventType.APP_GUARD.name }
        val dnsCount = logs.filter { it.eventType == ActivityEventType.DNS_BLOCKED.name }.sumOf { it.triggerCount }
        val blackoutCount = logs.filter { it.eventType == ActivityEventType.CONTENT_BLACKED_OUT.name }.sumOf { it.triggerCount }
        val skinCount = logs.filter { it.eventType == ActivityEventType.SKIN_MASKED.name }.sumOf { it.triggerCount }
        val latestTamper = logs.firstOrNull { it.eventType == ActivityEventType.APP_GUARD.name }
            ?.let { " Latest alert: ${it.target} (${it.categoryOrSource})." }
            ?: ""
        return "Tznius Guard Digest (${settings.tamperDigestFrequency.label}): " +
            "$tamperCount tamper alerts, $dnsCount DNS blocks, $skinCount skin masks, $blackoutCount blackouts.$latestTamper"
    }

    /**
     * Zero-permission Email composer intent (Play Store Internal Track compliant).
     */
    fun createEmailDigestIntent(email: String, subject: String, body: String): Intent {
        val uri = Uri.parse("mailto:${Uri.encode(email.trim())}")
        return Intent(Intent.ACTION_SENDTO, uri).apply {
            if (email.isNotBlank()) {
                putExtra(Intent.EXTRA_EMAIL, arrayOf(email.trim()))
            }
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
        }
    }

    /**
     * Zero-permission SMS composer intent (avoids prohibited SEND_SMS permission).
     */
    fun createSmsDigestIntent(phone: String, body: String): Intent {
        val cleanPhone = phone.trim()
        val uri = Uri.parse("smsto:${Uri.encode(cleanPhone)}")
        return Intent(Intent.ACTION_SENDTO, uri).apply {
            putExtra("sms_body", body)
        }
    }
}
