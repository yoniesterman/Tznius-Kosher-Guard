package com.example.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.TzniusGuardApp
import com.example.security.DowntimeScheduler
import com.example.security.TamperAlertManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class DowntimeScheduleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (action) {
                    ACTION_EVALUATE_DOWNTIME -> {
                        DowntimeScheduler.evaluateAndApply(context)
                    }
                    ACTION_DIGEST_REMINDER -> {
                        val app = context.applicationContext as? TzniusGuardApp ?: return@launch
                        val settings = app.securityManager.getSettingsSnapshot()
                        TamperAlertManager.postDigestReminderNotification(
                            context = context,
                            frequency = settings.tamperDigestFrequency
                        )
                        DowntimeScheduler.scheduleDigestReminderAlarm(context, settings)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "DowntimeScheduleReceiver error: ${e.message}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "DowntimeScheduleRcvr"
        const val ACTION_EVALUATE_DOWNTIME = "com.scriptedgenius.tzniusguard.EVALUATE_DOWNTIME"
        const val ACTION_DIGEST_REMINDER = "com.scriptedgenius.tzniusguard.DIGEST_REMINDER"
    }
}
