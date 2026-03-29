package com.coughcounter.domain

/**
 * Telemetry snapshot capturing the wall-clock times at each stage of the detection→persistence
 * pipeline for a single [com.coughcounter.detection.DetectionEvent].
 *
 * Used by the T10 latency harness to verify:
 *   p95(daily_count_updated_at − detected_at) ≤ 2 000 ms  (event-daily-contract.md §5)
 *
 * The [SharedFlow] of probes is exposed by [com.coughcounter.monitoring.LatencyProbeEmitter]
 * with replay=0 so that only live observers receive values — no buffering of old probes.
 *
 * @property eventId                    [com.coughcounter.detection.DetectionEvent.id] of the
 *                                      detection that triggered this probe.
 * @property detectedAtEpochMs          System.currentTimeMillis() captured immediately before
 *                                      calling [com.coughcounter.data.repository.CoughRepository.insertEvent].
 * @property persistedAtEpochMs         [com.coughcounter.data.model.CoughEvent.updatedAtEpochMs]
 *                                      returned by the successful insert — i.e., the wall-clock
 *                                      time set inside the Room transaction.
 * @property dailyCountUpdatedAtEpochMs Wall-clock time after the daily_counts row was updated.
 *                                      Equal to [persistedAtEpochMs] because both columns are
 *                                      set to the same `:nowMs` inside the same transaction
 *                                      (event-daily-contract.md §3.1).
 */
data class LatencyProbe(
    val eventId: String,
    val detectedAtEpochMs: Long,
    val persistedAtEpochMs: Long,
    val dailyCountUpdatedAtEpochMs: Long,
) {
    /** End-to-end latency from detection to persistence (ms). */
    val detectToPersistedMs: Long get() = persistedAtEpochMs - detectedAtEpochMs

    /** End-to-end latency from detection to daily-count update (ms). */
    val detectToDailyMs: Long get() = dailyCountUpdatedAtEpochMs - detectedAtEpochMs
}
