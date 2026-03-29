package com.coughcounter.monitoring

import kotlinx.coroutines.flow.StateFlow

/**
 * Public API for controlling the monitoring foreground service from UI and other consumers.
 *
 * The implementation ([MonitoringControllerImpl]) sends Intents to [MonitoringForegroundService]
 * and exposes the shared [MonitoringStateHolder] flow. Both the service and the controller are
 * bound to the same [MonitoringStateHolder] singleton, so state is coherent across the process.
 *
 * Bind this via Hilt — see [di.MonitoringModule].
 */
interface MonitoringController {
    /**
     * Request monitoring to start. Writes `monitoring_was_active = true` to SharedPreferences
     * and calls [android.content.Context.startForegroundService] with the appropriate Intent.
     */
    fun startMonitoring()

    /**
     * Request monitoring to stop cleanly. Writes `monitoring_was_active = false` to
     * SharedPreferences so that a subsequent reboot does NOT auto-resume (reliability-policy.md §2.5).
     */
    fun stopMonitoring()

    /** Hot [StateFlow] of the current [MonitoringState]. Never terminates. */
    fun observeMonitoringState(): StateFlow<MonitoringState>
}
