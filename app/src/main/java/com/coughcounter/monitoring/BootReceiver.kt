package com.coughcounter.monitoring

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.util.Log
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * BroadcastReceiver for [android.intent.action.BOOT_COMPLETED].
 *
 * On receipt, reads [MonitoringForegroundService.PREF_MONITORING_WAS_ACTIVE] from
 * SharedPreferences to determine whether monitoring was active before the reboot.
 * If true, attempts to restart [MonitoringForegroundService] via [startForegroundService()].
 *
 * Boot recovery policy: reliability-policy.md §2.5
 * OEM restriction policy: reliability-policy.md §4
 * Privacy: exported="false" per privacy-threat-model.md §5 (manifest enforced)
 * API level: minSdk = 26, so [startForegroundService()] is always appropriate (api-level-matrix.md).
 */
@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {

    @Inject
    lateinit var prefs: SharedPreferences

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val wasActive = prefs.getBoolean(
            MonitoringForegroundService.PREF_MONITORING_WAS_ACTIVE,
            false,
        )

        if (!wasActive) {
            // User had cleanly stopped monitoring before reboot — do not auto-resume
            Log.d("BootReceiver", "boot_recovery_attempted success=skip (was not active)")
            return
        }

        try {
            val serviceIntent = Intent(context, MonitoringForegroundService::class.java)
                .setAction(MonitoringForegroundService.ACTION_START)
            // startForegroundService() is required on API 26+ (api-level-matrix.md §Broadcast Receivers)
            context.startForegroundService(serviceIntent)
            Log.d("BootReceiver", "boot_recovery_attempted success=true")
        } catch (e: Exception) {
            // OEM battery restriction or security exception prevented the service start
            // Emit AUTO_RESUME_BLOCKED via a separate intent so the service can surface the
            // blocked notification without requiring audio capture (reliability-policy.md §2.5)
            Log.w("BootReceiver", "boot_recovery_attempted success=false: ${e.message}")
            broadcastAutoResumeBlocked(context)
        }
    }

    /**
     * Attempts to start [MonitoringForegroundService] in the AUTO_RESUME_BLOCKED state so that a
     * persistent notification is shown to the user even though monitoring cannot run.
     */
    private fun broadcastAutoResumeBlocked(context: Context) {
        try {
            val serviceIntent = Intent(context, MonitoringForegroundService::class.java)
                .setAction(MonitoringForegroundService.ACTION_AUTO_RESUME_BLOCKED)
            context.startForegroundService(serviceIntent)
        } catch (e: Exception) {
            // If we cannot start any service at all, log and give up — the user will see the
            // stale notification next time they open the app (state persisted in SharedPreferences)
            Log.e("BootReceiver", "Cannot start service for AUTO_RESUME_BLOCKED: ${e.message}")
        }
    }
}
