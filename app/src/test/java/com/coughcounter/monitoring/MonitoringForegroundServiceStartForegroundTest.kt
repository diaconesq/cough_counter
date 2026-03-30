package com.coughcounter.monitoring

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Unit tests for [MonitoringForegroundService.requiresMicrophoneServiceType].
 *
 * These are pure-Kotlin tests — no Android framework or Robolectric required — because the
 * decision logic is extracted into an `internal` companion function that operates only on
 * [MonitoringState] / [BlockedReason], which are plain Kotlin sealed/enum types.
 *
 * Regression guard for the SecurityException crash on Android 14+ (API 34):
 *   "Starting FGS with type microphone requires RECORD_AUDIO to be granted"
 * When RECORD_AUDIO is absent the service enters PERMISSION_DENIED_AUDIO blocked state and
 * must call startForeground WITHOUT FOREGROUND_SERVICE_TYPE_MICROPHONE.
 */
class MonitoringForegroundServiceStartForegroundTest {

    // -----------------------------------------------------------------------
    // PERMISSION_DENIED_AUDIO → must NOT use microphone service type
    // -----------------------------------------------------------------------

    @Test
    fun `PERMISSION_DENIED_AUDIO blocked state does not require microphone service type`() {
        val state = MonitoringState.Blocked(
            reason = BlockedReason.PERMISSION_DENIED_AUDIO,
            errorCode = "PERMISSION_DENIED_AUDIO",
            recoveryAction = RecoveryAction("Grant Permission", null),
        )
        assertThat(MonitoringForegroundService.requiresMicrophoneServiceType(state)).isFalse()
    }

    // -----------------------------------------------------------------------
    // All other states → must use microphone service type
    // -----------------------------------------------------------------------

    @Test
    fun `Active state requires microphone service type`() {
        assertThat(
            MonitoringForegroundService.requiresMicrophoneServiceType(MonitoringState.Active()),
        ).isTrue()
    }

    @Test
    fun `Stopped state requires microphone service type`() {
        assertThat(
            MonitoringForegroundService.requiresMicrophoneServiceType(MonitoringState.Stopped),
        ).isTrue()
    }

    @Test
    fun `MICROPHONE_UNAVAILABLE blocked state requires microphone service type`() {
        val state = MonitoringState.Blocked(
            reason = BlockedReason.MICROPHONE_UNAVAILABLE,
            errorCode = "MICROPHONE_UNAVAILABLE",
            recoveryAction = RecoveryAction("Close Other Audio Apps", null),
        )
        assertThat(MonitoringForegroundService.requiresMicrophoneServiceType(state)).isTrue()
    }

    @Test
    fun `FOREGROUND_SERVICE_START_FAILED blocked state requires microphone service type`() {
        val state = MonitoringState.Blocked(
            reason = BlockedReason.FOREGROUND_SERVICE_START_FAILED,
            errorCode = "FOREGROUND_SERVICE_START_FAILED",
            recoveryAction = RecoveryAction("Check Settings", null),
        )
        assertThat(MonitoringForegroundService.requiresMicrophoneServiceType(state)).isTrue()
    }

    @Test
    fun `AUTO_RESUME_BLOCKED blocked state requires microphone service type`() {
        val state = MonitoringState.Blocked(
            reason = BlockedReason.AUTO_RESUME_BLOCKED,
            errorCode = "AUTO_RESUME_BLOCKED",
            recoveryAction = RecoveryAction("Resume Monitoring", null),
        )
        assertThat(MonitoringForegroundService.requiresMicrophoneServiceType(state)).isTrue()
    }

    // -----------------------------------------------------------------------
    // Exhaustive: all BlockedReasons except PERMISSION_DENIED_AUDIO use mic type
    // -----------------------------------------------------------------------

    @Test
    fun `only PERMISSION_DENIED_AUDIO opts out of microphone service type`() {
        val optOut = BlockedReason.values().filter { reason ->
            val state = MonitoringState.Blocked(
                reason = reason,
                errorCode = reason.name,
                recoveryAction = RecoveryAction("Fix", null),
            )
            !MonitoringForegroundService.requiresMicrophoneServiceType(state)
        }
        assertThat(optOut).containsExactly(BlockedReason.PERMISSION_DENIED_AUDIO)
    }
}
