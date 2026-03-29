package com.coughcounter.ui

import com.coughcounter.monitoring.BlockedReason
import com.coughcounter.monitoring.MonitoringController
import com.coughcounter.monitoring.MonitoringState
import com.coughcounter.monitoring.RecoveryAction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * In-memory fake [MonitoringController] for UI tests.
 *
 * Starts in [MonitoringState.Stopped] by default. Tests may call [reset] to restore initial state.
 *
 * Exposes [startCalled] and [stopCalled] flags so tests can assert whether the corresponding
 * monitoring lifecycle methods were invoked without inspecting the live state machine.
 */
class FakeMonitoringController : MonitoringController {

    private val _state = MutableStateFlow<MonitoringState>(MonitoringState.Stopped)

    /** True after [startMonitoring] has been called at least once since the last [reset]. */
    var startCalled: Boolean = false
        private set

    /** True after [stopMonitoring] has been called at least once since the last [reset]. */
    var stopCalled: Boolean = false
        private set

    /** Reset to [MonitoringState.Stopped] and clear call flags — call from @Before to isolate tests. */
    fun reset() {
        _state.value = MonitoringState.Stopped
        startCalled = false
        stopCalled = false
    }

    /** Directly push any [MonitoringState] — use in tests to simulate blocked / active / stopped. */
    fun setState(state: MonitoringState) {
        _state.value = state
    }

    /**
     * Convenience helper: transitions directly to [MonitoringState.Blocked] so tests can exercise
     * the blocked-state UI without going through the real foreground service.
     */
    fun simulateBlocked(
        reason: BlockedReason,
        errorCode: String,
        recoveryLabel: String,
        recoveryDeepLink: String? = null,
    ) {
        _state.value = MonitoringState.Blocked(
            reason = reason,
            errorCode = errorCode,
            recoveryAction = RecoveryAction(label = recoveryLabel, deepLink = recoveryDeepLink),
        )
    }

    override fun startMonitoring() {
        startCalled = true
        _state.value = MonitoringState.Active
    }

    override fun stopMonitoring() {
        stopCalled = true
        _state.value = MonitoringState.Stopped
    }

    override fun observeMonitoringState(): StateFlow<MonitoringState> = _state
}
