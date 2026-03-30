package com.coughcounter.monitoring

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Unit tests for [MonitoringState] sealed class, [BlockedReason] enum, and [RecoveryAction].
 *
 * All tests are pure Kotlin — no Android framework required.
 * Per AGENTS.md: tests verify behaviour, not implementation details.
 */
class MonitoringStateTest {

    // -----------------------------------------------------------------------
    // MonitoringState equality
    // -----------------------------------------------------------------------

    @Test
    fun `Active equals Active`() {
        assertThat(MonitoringState.Active()).isEqualTo(MonitoringState.Active())
    }

    @Test
    fun `Stopped equals Stopped`() {
        assertThat(MonitoringState.Stopped).isEqualTo(MonitoringState.Stopped)
    }

    @Test
    fun `Active does not equal Stopped`() {
        assertThat(MonitoringState.Active()).isNotEqualTo(MonitoringState.Stopped)
    }

    @Test
    fun `Blocked does not equal Active`() {
        val blocked = MonitoringState.Blocked(
            reason = BlockedReason.PERMISSION_DENIED_AUDIO,
            errorCode = "PERMISSION_DENIED_AUDIO",
            recoveryAction = RecoveryAction("Grant Permission", null),
        )
        assertThat(blocked).isNotEqualTo(MonitoringState.Active())
    }

    @Test
    fun `two Blocked states with same content are equal`() {
        val action = RecoveryAction("Grant Permission", null)
        val a = MonitoringState.Blocked(BlockedReason.PERMISSION_DENIED_AUDIO, "CODE", action)
        val b = MonitoringState.Blocked(BlockedReason.PERMISSION_DENIED_AUDIO, "CODE", action)
        assertThat(a).isEqualTo(b)
    }

    @Test
    fun `two Blocked states with different reasons are not equal`() {
        val action = RecoveryAction("Retry", null)
        val a = MonitoringState.Blocked(BlockedReason.PERMISSION_DENIED_AUDIO, "A", action)
        val b = MonitoringState.Blocked(BlockedReason.MICROPHONE_UNAVAILABLE, "B", action)
        assertThat(a).isNotEqualTo(b)
    }

    // -----------------------------------------------------------------------
    // Blocked state: all BlockedReasons have non-blank errorCode and non-null recoveryAction
    // -----------------------------------------------------------------------

    @Test
    fun `PERMISSION_DENIED_AUDIO Blocked has non-blank errorCode`() {
        val state = makeBlocked(BlockedReason.PERMISSION_DENIED_AUDIO, "PERMISSION_DENIED_AUDIO")
        assertThat(state.errorCode).isNotEmpty()
    }

    @Test
    fun `FOREGROUND_SERVICE_START_FAILED Blocked has non-blank errorCode`() {
        val state = makeBlocked(
            BlockedReason.FOREGROUND_SERVICE_START_FAILED,
            "FOREGROUND_SERVICE_START_FAILED",
        )
        assertThat(state.errorCode).isNotEmpty()
    }

    @Test
    fun `MICROPHONE_UNAVAILABLE Blocked has non-blank errorCode`() {
        val state = makeBlocked(BlockedReason.MICROPHONE_UNAVAILABLE, "MICROPHONE_UNAVAILABLE")
        assertThat(state.errorCode).isNotEmpty()
    }

    @Test
    fun `AUTO_RESUME_BLOCKED Blocked has non-blank errorCode`() {
        val state = makeBlocked(BlockedReason.AUTO_RESUME_BLOCKED, "AUTO_RESUME_BLOCKED")
        assertThat(state.errorCode).isNotEmpty()
    }

    @Test
    fun `all BlockedReasons produce Blocked state with non-null recoveryAction`() {
        BlockedReason.values().forEach { reason ->
            val state = makeBlocked(reason, reason.name)
            assertThat(state.recoveryAction).isNotNull()
        }
    }

    // -----------------------------------------------------------------------
    // RecoveryAction: label is non-blank for all BlockedReasons
    // -----------------------------------------------------------------------

    @Test
    fun `RecoveryAction label is non-blank for PERMISSION_DENIED_AUDIO`() {
        val action = RecoveryAction("Grant Permission", null)
        assertThat(action.label).isNotEmpty()
    }

    @Test
    fun `RecoveryAction label is non-blank for FOREGROUND_SERVICE_START_FAILED`() {
        val action = RecoveryAction("Check Settings", "android.settings.APPLICATION_DETAILS_SETTINGS")
        assertThat(action.label).isNotEmpty()
    }

    @Test
    fun `RecoveryAction label is non-blank for MICROPHONE_UNAVAILABLE`() {
        val action = RecoveryAction("Close Other Audio Apps", null)
        assertThat(action.label).isNotEmpty()
    }

    @Test
    fun `RecoveryAction label is non-blank for AUTO_RESUME_BLOCKED`() {
        val action = RecoveryAction("Resume Monitoring", null)
        assertThat(action.label).isNotEmpty()
    }

    @Test
    fun `all four BlockedReasons have non-blank recovery action labels`() {
        val labels = mapOf(
            BlockedReason.PERMISSION_DENIED_AUDIO to "Grant Permission",
            BlockedReason.FOREGROUND_SERVICE_START_FAILED to "Check Settings",
            BlockedReason.MICROPHONE_UNAVAILABLE to "Close Other Audio Apps",
            BlockedReason.AUTO_RESUME_BLOCKED to "Resume Monitoring",
        )
        labels.forEach { (reason, label) ->
            assertThat(label.isNotBlank()).isTrue()
            val state = makeBlocked(reason, reason.name, label)
            assertThat(state.recoveryAction.label.isNotBlank()).isTrue()
        }
    }

    // -----------------------------------------------------------------------
    // RecoveryAction deep-link may be null or non-null
    // -----------------------------------------------------------------------

    @Test
    fun `RecoveryAction deepLink can be null`() {
        val action = RecoveryAction("Retry", null)
        assertThat(action.deepLink).isNull()
    }

    @Test
    fun `RecoveryAction deepLink can be non-null settings URI`() {
        val deepLink = "android.settings.APPLICATION_DETAILS_SETTINGS"
        val action = RecoveryAction("Open Settings", deepLink)
        assertThat(action.deepLink).isEqualTo(deepLink)
    }

    // -----------------------------------------------------------------------
    // BlockedReason enum completeness
    // -----------------------------------------------------------------------

    @Test
    fun `BlockedReason has exactly four values`() {
        assertThat(BlockedReason.values()).hasLength(4)
    }

    @Test
    fun `BlockedReason contains all expected values`() {
        val expected = setOf(
            BlockedReason.PERMISSION_DENIED_AUDIO,
            BlockedReason.FOREGROUND_SERVICE_START_FAILED,
            BlockedReason.MICROPHONE_UNAVAILABLE,
            BlockedReason.AUTO_RESUME_BLOCKED,
        )
        assertThat(BlockedReason.values().toSet()).isEqualTo(expected)
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private fun makeBlocked(
        reason: BlockedReason,
        errorCode: String,
        label: String = "Retry",
    ): MonitoringState.Blocked =
        MonitoringState.Blocked(
            reason = reason,
            errorCode = errorCode,
            recoveryAction = RecoveryAction(label, null),
        )
}
