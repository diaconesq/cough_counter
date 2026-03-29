package com.coughcounter.monitoring

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Process-scoped holder for the shared [MonitoringState] flow.
 *
 * Both [MonitoringForegroundService] and [MonitoringControllerImpl] inject this singleton so
 * that state updates made inside the service are immediately visible to UI observers collecting
 * the flow from [MonitoringController.observeMonitoringState].
 *
 * Hilt binds this as a [Singleton] in [di.MonitoringModule].
 */
@Singleton
class MonitoringStateHolder @Inject constructor() {

    private val _state: MutableStateFlow<MonitoringState> =
        MutableStateFlow(MonitoringState.Stopped)

    /** Read-only view of the current monitoring state. */
    val state: StateFlow<MonitoringState> = _state.asStateFlow()

    /** Called by [MonitoringForegroundService] whenever the service transitions between states. */
    fun updateState(newState: MonitoringState) {
        _state.value = newState
    }
}
