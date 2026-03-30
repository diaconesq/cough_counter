package com.coughcounter.monitoring

/**
 * Sealed class representing the current state of the monitoring foreground service.
 *
 * Transitions are defined in docs/PRD.yaml §state_machines.MonitoringServiceLifecycle and
 * enforced by MonitoringForegroundService (T5).
 *
 * Observable via [MonitoringController.observeMonitoringState].
 */
sealed class MonitoringState {

    /** Monitoring is running: AudioRecord is held and the detection pipeline is active. */
    data class Active(
        /** True while ambient noise is too high for reliable detection; detections are suppressed. */
        val ambientNoisy: Boolean = false,
    ) : MonitoringState()

    /**
     * Monitoring cannot run and is waiting for a user or environmental condition to be resolved.
     *
     * Per reliability-policy.md §3: entering Blocked is always visible to the user —
     * silent monitoring failure is explicitly prohibited.
     */
    data class Blocked(
        val reason: BlockedReason,
        /** Machine-readable error code corresponding to docs/PRD.yaml §errors. */
        val errorCode: String,
        /** Describes the action the user or system should take to exit the blocked state. */
        val recoveryAction: RecoveryAction,
    ) : MonitoringState()

    /** Monitoring has been cleanly stopped by the user. AudioRecord is released. */
    object Stopped : MonitoringState()
}

/**
 * Discriminates the cause of a [MonitoringState.Blocked] state.
 *
 * Maps to the four error codes in docs/PRD.yaml §errors and reliability-policy.md §3.2.
 */
enum class BlockedReason {
    /** RECORD_AUDIO permission not granted or revoked at runtime. */
    PERMISSION_DENIED_AUDIO,

    /**
     * Service cannot enter the foreground:
     *  - POST_NOTIFICATIONS denied on API 33+, or
     *  - startForeground() threw ForegroundServiceStartNotAllowedException, or
     *  - OEM battery restriction prevented the service from starting.
     */
    FOREGROUND_SERVICE_START_FAILED,

    /**
     * AudioRecord failed to initialise (another app holds exclusive mic access or hardware error).
     * Auto-recovery polling is started immediately (reliability-policy.md §5).
     */
    MICROPHONE_UNAVAILABLE,

    /**
     * BOOT_COMPLETED was received, monitoring was active at shutdown, but the service restart
     * was blocked by OEM battery policy (reliability-policy.md §2.5, §3.2 TRIGGER-4).
     */
    AUTO_RESUME_BLOCKED,
}

/**
 * Describes the corrective action available to the user or system to exit [MonitoringState.Blocked].
 *
 * @param label    Human-readable label for a CTA button (e.g. "Grant Permission").
 * @param deepLink Optional URI deep-link — typically to Android Settings. Null when no
 *                 system settings page is relevant (e.g. auto-recovery in progress).
 */
data class RecoveryAction(
    val label: String,
    val deepLink: String?,
)
