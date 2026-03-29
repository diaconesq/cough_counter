package com.coughcounter.monitoring

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Process-scoped emitter for [RecoveryEvent]s.
 *
 * Emits when [MonitoringForegroundService] detects a START_STICKY restart while monitoring
 * was previously active (the "was_running" flag in SharedPreferences).
 *
 * SharedFlow configuration:
 *  - `replay = 0`      → only live subscribers receive the event; stale recovery events
 *                        are irrelevant once the pipeline has resumed.
 *  - `extraBufferCapacity = 16` → enough to avoid blocking the service during startup.
 */
@Singleton
class RecoveryEventEmitter @Inject constructor() {

    private val _recoveryFlow = MutableSharedFlow<RecoveryEvent>(
        replay = 0,
        extraBufferCapacity = 16,
    )

    /** Hot [SharedFlow] of [RecoveryEvent]s. Never completes. */
    val recoveryFlow: SharedFlow<RecoveryEvent> = _recoveryFlow.asSharedFlow()

    /**
     * Fire-and-forget emit of [event].
     *
     * Returns `true` if buffered or received by a subscriber; `false` if dropped (no buffer
     * space). Recovery-event loss is acceptable — the gap is already logged before this call.
     */
    fun tryEmit(event: RecoveryEvent): Boolean = _recoveryFlow.tryEmit(event)
}
