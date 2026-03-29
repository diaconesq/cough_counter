package com.coughcounter.monitoring

/**
 * Emitted when [MonitoringForegroundService] detects that it was restarted by the OS
 * (START_STICKY recovery) while monitoring was previously active.
 *
 * The service distinguishes a clean restart (AUTO_RESUME from boot, handled by [BootReceiver])
 * from a mid-session process kill (what this event represents). In both cases the pipeline
 * resumes normally; this event exists solely to surface the gap to telemetry and tests.
 *
 * Exposed via [RecoveryEventEmitter.recoveryFlow].
 *
 * @property restartedAtMs   System.currentTimeMillis() captured at the moment the restart
 *                           was detected inside [MonitoringForegroundService.onStartCommand].
 * @property estimatedGapMs  Approximate duration (ms) of the monitoring gap.
 *                           Derived as `restartedAtMs − PREF_LAST_RUNNING_TIME`.
 *                           Not a precise measurement — it reflects the last time the
 *                           preference was written, not the exact moment the service was killed.
 */
data class RecoveryEvent(
    val restartedAtMs: Long,
    val estimatedGapMs: Long,
)
