package com.coughcounter.monitoring

import com.coughcounter.domain.LatencyProbe
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Process-scoped emitter for [LatencyProbe] telemetry.
 *
 * Exposed as a [SharedFlow] with:
 *  - `replay = 0`      → no buffering of old probes; only live subscribers receive values.
 *  - `extraBufferCapacity = 64` → avoids blocking the pipeline on slow observers;
 *    overflow is dropped oldest (probe loss is acceptable for telemetry).
 *
 * Inject this singleton in consumers that want to observe pipeline latency — e.g., the T10
 * latency test harness or instrumentation test cases.
 */
@Singleton
class LatencyProbeEmitter @Inject constructor() {

    private val _probeFlow = MutableSharedFlow<LatencyProbe>(
        replay = 0,
        extraBufferCapacity = 64,
    )

    /** Hot [SharedFlow] of emitted [LatencyProbe]s. Never completes. */
    val probeFlow: SharedFlow<LatencyProbe> = _probeFlow.asSharedFlow()

    /**
     * Attempt to emit [probe] to all current subscribers.
     *
     * Returns `true` if at least one subscriber received it or it was buffered;
     * `false` if the buffer is full and the probe was dropped. Probe loss is acceptable
     * for telemetry (non-blocking fire-and-forget semantics).
     */
    fun tryEmit(probe: LatencyProbe): Boolean = _probeFlow.tryEmit(probe)
}
