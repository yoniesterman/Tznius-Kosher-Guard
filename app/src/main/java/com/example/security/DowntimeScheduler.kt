package com.example.security

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.TzniusGuardApp
import com.example.data.model.ActivityEventType
import com.example.data.model.AppPolicyMode
import com.example.data.model.DigestFrequency
import com.example.receivers.DowntimeScheduleReceiver
import com.example.vpn.TzniusVpnService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Calendar
import java.util.Locale

object DowntimeScheduler {

    private const val TAG = "DowntimeScheduler"
    private const val REQ_CODE_DOWNTIME = 4101
    private const val REQ_CODE_DIGEST = 4102
    private const val WINDOW_LENGTH_MS = 10 * 60 * 1000L // Inexact 10-minute window (zero special alarm permissions)

    private val _isDowntimeActiveFlow = MutableStateFlow(false)
    val isDowntimeActiveFlow: StateFlow<Boolean> = _isDowntimeActiveFlow.asStateFlow()

    /**
     * Pure, deterministic schedule evaluator handling both overnight windows (e.g. 21:00 -> 07:00)
     * and daytime windows (e.g. 13:00 -> 15:00), day-of-week masks, and parent PIN overrides.
     */
    fun isDowntimeActiveAt(
        settings: GuardSettingsSnapshot,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        if (!settings.downtimeEnabled) return false
        if (settings.downtimeOverrideUntilMillis > nowMillis) return false
        if (settings.downtimeDays.isEmpty()) return false

        val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val today = cal.get(Calendar.DAY_OF_WEEK) // 1 = Sunday .. 7 = Saturday
        val yesterday = if (today == Calendar.SUNDAY) Calendar.SATURDAY else today - 1

        val nowMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val startMinutes = settings.downtimeStartHour * 60 + settings.downtimeStartMinute
        val endMinutes = settings.downtimeEndHour * 60 + settings.downtimeEndMinute

        return when {
            startMinutes == endMinutes -> {
                // Full 24-hour freeze on selected days
                today in settings.downtimeDays
            }
            startMinutes < endMinutes -> {
                // Same-day window (e.g. 13:00 -> 15:30)
                today in settings.downtimeDays && nowMinutes in startMinutes until endMinutes
            }
            else -> {
                // Overnight window (e.g. 21:00 -> 07:00)
                (nowMinutes >= startMinutes && today in settings.downtimeDays) ||
                    (nowMinutes < endMinutes && yesterday in settings.downtimeDays)
            }
        }
    }

    /**
     * Computes the next upcoming schedule boundary (start, end, or override expiry) in epoch millis.
     */
    fun computeNextTransitionMillis(
        settings: GuardSettingsSnapshot,
        nowMillis: Long = System.currentTimeMillis()
    ): Long {
        if (settings.downtimeOverrideUntilMillis > nowMillis) {
            return settings.downtimeOverrideUntilMillis
        }

        val candidates = mutableListOf<Long>()
        val base = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        for (dayOffset in 0..8) {
            val startCal = (base.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, dayOffset)
                set(Calendar.HOUR_OF_DAY, settings.downtimeStartHour)
                set(Calendar.MINUTE, settings.downtimeStartMinute)
            }
            if (startCal.timeInMillis > nowMillis + 5_000L &&
                startCal.get(Calendar.DAY_OF_WEEK) in settings.downtimeDays
            ) {
                candidates.add(startCal.timeInMillis)
            }

            val endCal = (base.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, dayOffset)
                set(Calendar.HOUR_OF_DAY, settings.downtimeEndHour)
                set(Calendar.MINUTE, settings.downtimeEndMinute)
            }
            if (endCal.timeInMillis > nowMillis + 5_000L) {
                candidates.add(endCal.timeInMillis)
            }
        }

        return candidates.minOrNull() ?: (nowMillis + 60 * 60 * 1000L)
    }

    fun formatTime(hour: Int, minute: Int): String {
        val h12 = when {
            hour == 0 -> 12
            hour > 12 -> hour - 12
            else -> hour
        }
        val amPm = if (hour < 12) "AM" else "PM"
        return String.format(Locale.US, "%d:%02d %s", h12, minute, amPm)
    }

    fun formatWindow(settings: GuardSettingsSnapshot): String {
        return "${formatTime(settings.downtimeStartHour, settings.downtimeStartMinute)} – " +
            formatTime(settings.downtimeEndHour, settings.downtimeEndMinute)
    }

    fun dayShortLabel(dayOfWeek: Int): String = when (dayOfWeek) {
        Calendar.SUNDAY -> "Sun"
        Calendar.MONDAY -> "Mon"
        Calendar.TUESDAY -> "Tue"
        Calendar.WEDNESDAY -> "Wed"
        Calendar.THURSDAY -> "Thu"
        Calendar.FRIDAY -> "Fri"
        Calendar.SATURDAY -> "Sat"
        else -> "?"
    }

    /**
     * Evaluates the current downtime state, applies or releases OS app freeze + VPN downtime DNS lock,
     * and schedules the next inexact transition alarm + digest reminder.
     */
    suspend fun evaluateAndApply(context: Context): Boolean {
        val app = context.applicationContext as? TzniusGuardApp ?: return false
        val settings = app.securityManager.getSettingsSnapshot()
        val now = System.currentTimeMillis()

        // Clear expired override cleanly
        if (settings.downtimeOverrideUntilMillis in 1..now) {
            app.securityManager.setDowntimeOverrideUntilMillis(0L)
        }

        val active = isDowntimeActiveAt(settings, now)
        val previous = _isDowntimeActiveFlow.value
        _isDowntimeActiveFlow.value = active

        // 1. Apply/release OS-level app suspension if Device/Profile Owner is active
        if (GuardDeviceAdminReceiver.isDeviceOrProfileOwner(context)) {
            val installed = app.repository.loadInstalledLauncherApps()
            val blocked = installed
                .filter { it.policyMode == AppPolicyMode.BLOCKED }
                .map { it.packageName }
                .toSet()
            val filtered = installed
                .filter { it.policyMode == AppPolicyMode.FILTERED }
                .map { it.packageName }
                .toSet()
            val trusted = installed
                .filter { it.policyMode == AppPolicyMode.TRUSTED_BYPASS }
                .map { it.packageName }
                .toSet()

            val keepSuspended = if (settings.lockToSafeBrowser) {
                blocked + GuardDeviceAdminReceiver.EXTERNAL_BROWSER_PACKAGES
            } else {
                blocked
            }

            if (active) {
                val freezeTargets = if (settings.downtimeIncludeTrustedApps) {
                    filtered + trusted
                } else {
                    filtered
                }
                val count = GuardDeviceAdminReceiver.suspendPackagesSafe(
                    context = context,
                    targetPackages = freezeTargets
                )
                if (!previous && count > 0) {
                    app.repository.logActivity(
                        type = ActivityEventType.APP_GUARD,
                        target = "Scheduled Downtime Active",
                        categoryOrSource = "Bedtime Freeze ($count apps)",
                        details = "Froze $count apps for scheduled downtime (${formatWindow(settings)})"
                    )
                }
            } else {
                // Unfreeze Filtered + Trusted apps while keeping Blocked apps & locked browsers suspended
                GuardDeviceAdminReceiver.restorePackagesSafe(
                    context = context,
                    packagesToRestore = filtered + trusted,
                    packagesToKeepSuspended = keepSuspended
                )
                if (previous) {
                    app.repository.logActivity(
                        type = ActivityEventType.APP_GUARD,
                        target = "Scheduled Downtime Ended",
                        categoryOrSource = "Normal Access Restored",
                        details = "Restored apps after downtime window (${formatWindow(settings)})"
                    )
                }
            }
        }

        // 2. Refresh VPN DNS rules so Downtime DNS Lock engages/disengages immediately
        TzniusVpnService.reloadRules(context)

        // 3. Schedule next transition & digest reminder using zero-permission AlarmManager.setWindow()
        scheduleNextDowntimeAlarm(context, settings, now)
        scheduleDigestReminderAlarm(context, settings, now)

        return active
    }

    private fun scheduleNextDowntimeAlarm(
        context: Context,
        settings: GuardSettingsSnapshot,
        nowMillis: Long
    ) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(context, DowntimeScheduleReceiver::class.java).apply {
            action = DowntimeScheduleReceiver.ACTION_EVALUATE_DOWNTIME
        }
        val pi = PendingIntent.getBroadcast(
            context,
            REQ_CODE_DOWNTIME,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        if (!settings.downtimeEnabled) {
            am.cancel(pi)
            return
        }

        val triggerAt = computeNextTransitionMillis(settings, nowMillis)
        runCatching {
            am.setWindow(AlarmManager.RTC_WAKEUP, triggerAt, WINDOW_LENGTH_MS, pi)
        }.onFailure { err ->
            Log.w(TAG, "Unable to schedule downtime window alarm: ${err.message}")
        }
    }

    fun scheduleDigestReminderAlarm(
        context: Context,
        settings: GuardSettingsSnapshot,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(context, DowntimeScheduleReceiver::class.java).apply {
            action = DowntimeScheduleReceiver.ACTION_DIGEST_REMINDER
        }
        val pi = PendingIntent.getBroadcast(
            context,
            REQ_CODE_DIGEST,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        if (settings.tamperDigestFrequency == DigestFrequency.INSTANT_ONLY) {
            am.cancel(pi)
            return
        }

        val intervalMs = settings.tamperDigestFrequency.intervalHours * 60L * 60L * 1000L
        val triggerAt = nowMillis + intervalMs
        runCatching {
            am.setWindow(AlarmManager.RTC_WAKEUP, triggerAt, 30 * 60 * 1000L, pi)
        }.onFailure { err ->
            Log.w(TAG, "Unable to schedule digest reminder alarm: ${err.message}")
        }
    }
}
