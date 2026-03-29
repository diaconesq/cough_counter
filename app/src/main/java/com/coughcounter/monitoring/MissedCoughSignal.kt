package com.coughcounter.monitoring

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Singleton signal bus for the "missed cough capture" workflow.
 *
 * When [MonitoringForegroundService] handles [MonitoringForegroundService.ACTION_CAPTURE_MISSED_COUGH],
 * it writes the full 30-second ring buffer to a WAV file and emits the absolute path here.
 *
 * The UI layer observes [missedCoughCaptured] to open the FnCaptureScreen where the user can
 * label the captured audio as a false negative.
 *
 * A replay of 1 ensures the UI can collect the path even if it subscribes slightly after the
 * emission (e.g., Activity re-creation on orientation change).
 */
@Singleton
class MissedCoughSignal @Inject constructor() {

    private val _missedCoughCaptured = MutableSharedFlow<String>(
        replay = 1,
        extraBufferCapacity = 1,
    )

    /** Emits the absolute path of the WAV file written for a missed-cough capture. */
    val missedCoughCaptured: SharedFlow<String> = _missedCoughCaptured.asSharedFlow()

    /**
     * Tries to emit [path] on [missedCoughCaptured].
     * Never suspends; drops the value only if the internal buffer is full (capacity = 2).
     */
    fun emit(path: String) {
        _missedCoughCaptured.tryEmit(path)
    }
}
