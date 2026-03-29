package com.coughcounter.monitoring

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Implementation of [MonitoringController].
 *
 * Sends Intents to [MonitoringForegroundService] for start/stop and surfaces the shared
 * [MonitoringStateHolder] flow for state observation.
 */
@Singleton
class MonitoringControllerImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val stateHolder: MonitoringStateHolder,
    private val prefs: SharedPreferences,
) : MonitoringController {

    override fun startMonitoring() {
        prefs.edit()
            .putBoolean(MonitoringForegroundService.PREF_MONITORING_WAS_ACTIVE, true)
            .apply()
        val intent = Intent(context, MonitoringForegroundService::class.java)
            .setAction(MonitoringForegroundService.ACTION_START)
        context.startForegroundService(intent)
    }

    override fun stopMonitoring() {
        prefs.edit()
            .putBoolean(MonitoringForegroundService.PREF_MONITORING_WAS_ACTIVE, false)
            .apply()
        val intent = Intent(context, MonitoringForegroundService::class.java)
            .setAction(MonitoringForegroundService.ACTION_STOP)
        // startService (not startForegroundService) because the service is already running
        context.startService(intent)
    }

    override fun observeMonitoringState(): StateFlow<MonitoringState> = stateHolder.state
}
