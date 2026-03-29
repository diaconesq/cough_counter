package com.coughcounter.ui

import com.coughcounter.monitoring.MonitoringController
import com.coughcounter.monitoring.MonitoringState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * In-memory fake [MonitoringController] for UI tests.
 *
 * Starts in [MonitoringState.Stopped] by default. Tests may call [reset] to restore initial state.
 */
class FakeMonitoringController : MonitoringController {

    private val _state = MutableStateFlow<MonitoringState>(MonitoringState.Stopped)

    /** Reset to [MonitoringState.Stopped] — call from @Before to isolate tests. */
    fun reset() {
        _state.value = MonitoringState.Stopped
    }

    override fun startMonitoring() {
        _state.value = MonitoringState.Active
    }

    override fun stopMonitoring() {
        _state.value = MonitoringState.Stopped
    }

    override fun observeMonitoringState(): StateFlow<MonitoringState> = _state
}
