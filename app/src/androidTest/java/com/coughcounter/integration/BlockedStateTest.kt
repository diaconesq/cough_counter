package com.coughcounter.integration

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.coughcounter.monitoring.BlockedReason
import com.coughcounter.monitoring.MonitoringState
import com.coughcounter.monitoring.MonitoringStateHolder
import com.coughcounter.monitoring.RecoveryAction
import com.coughcounter.notification.MonitoringNotificationManager
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented blocked-state validation tests for all four [BlockedReason] error codes.
 *
 * Each test verifies that:
 *  1. [MonitoringStateHolder] transitions to [MonitoringState.Blocked] with the correct reason.
 *  2. The [MonitoringState.Blocked.errorCode] matches the canonical error code string.
 *  3. [MonitoringState.Blocked.recoveryAction] carries a non-empty, actionable guidance label.
 *  4. The persistent notification built by [MonitoringNotificationManager] includes an action
 *     button — ensuring silent monitoring failure is impossible (reliability-policy.md §3.1).
 *  5. The service is NOT in [MonitoringState.Active] after entering the blocked state.
 *
 * Tests use [MonitoringStateHolder] and [MonitoringNotificationManager] directly and do **not**
 * require a live [com.coughcounter.monitoring.MonitoringForegroundService]; they replicate the
 * exact logic executed inside [MonitoringForegroundService.enterBlockedState] and
 * [MonitoringForegroundService.handleAutoResumeBlocked].
 *
 * Error codes validated: PERMISSION_DENIED_AUDIO, MICROPHONE_UNAVAILABLE,
 * FOREGROUND_SERVICE_START_FAILED, AUTO_RESUME_BLOCKED.
 */
@ExperimentalCoroutinesApi
@RunWith(AndroidJUnit4::class)
class BlockedStateTest {

    private lateinit var stateHolder: MonitoringStateHolder
    private lateinit var notificationManager: MonitoringNotificationManager
    private lateinit var context: Context

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        stateHolder = MonitoringStateHolder()
        notificationManager = MonitoringNotificationManager(context)
    }

    // -----------------------------------------------------------------------
    // PERMISSION_DENIED_AUDIO
    // -----------------------------------------------------------------------

    /**
     * Simulates [MonitoringForegroundService.runPrechecksAndStartPipeline] step 1:
     * RECORD_AUDIO permission not granted or revoked at runtime.
     *
     * Assertions:
     *  - State transitions to Blocked with PERMISSION_DENIED_AUDIO reason.
     *  - errorCode = "PERMISSION_DENIED_AUDIO".
     *  - recoveryAction.label = "Grant Permission" (deep-link to Settings).
     *  - Notification has an action button (settings deep-link CTA).
     *  - State is NOT Active (no silent monitoring).
     */
    @Test
    fun permissionDeniedAudioStateEmittedWithActionableGuidance() = runTest {
        val blocked = MonitoringState.Blocked(
            reason = BlockedReason.PERMISSION_DENIED_AUDIO,
            errorCode = "PERMISSION_DENIED_AUDIO",
            recoveryAction = RecoveryAction(
                label = "Grant Permission",
                deepLink = android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            ),
        )
        stateHolder.updateState(blocked)

        val observedState = stateHolder.state.value

        // State kind
        assertThat(observedState).isInstanceOf(MonitoringState.Blocked::class.java)
        val blockedState = observedState as MonitoringState.Blocked

        // Blocked reason matches
        assertThat(blockedState.reason).isEqualTo(BlockedReason.PERMISSION_DENIED_AUDIO)

        // Machine-readable error code must match canonical string
        assertThat(blockedState.errorCode).isEqualTo("PERMISSION_DENIED_AUDIO")

        // Actionable guidance text must be non-empty
        assertThat(blockedState.recoveryAction.label).isNotEmpty()
        assertThat(blockedState.recoveryAction.label).isEqualTo("Grant Permission")

        // Deep-link to Settings is required for permission recovery
        assertThat(blockedState.recoveryAction.deepLink).isNotNull()
        assertThat(blockedState.recoveryAction.deepLink).isNotEmpty()

        // Notification must render an action button (non-silent blocked state)
        val notification = notificationManager.buildNotification(blockedState)
        assertThat(notification.actions).isNotNull()
        assertThat(notification.actions).isNotEmpty()
        assertThat(notification.actions[0].actionIntent).isNotNull()

        // Notification content must surface the blocked text
        val content = notificationManager.buildContent(blockedState)
        assertThat(content.text).contains("Microphone permission required")
        assertThat(content.actionLabel).isEqualTo("Grant Permission")

        // Silent monitoring is prohibited: state must NOT be Active
        assertThat(observedState).isNotInstanceOf(MonitoringState.Active::class.java)
    }

    // -----------------------------------------------------------------------
    // MICROPHONE_UNAVAILABLE
    // -----------------------------------------------------------------------

    /**
     * Simulates [MonitoringForegroundService.runPrechecksAndStartPipeline] step 3:
     * AudioRecord initialisation fails (competing app holds exclusive mic access).
     *
     * Assertions:
     *  - State transitions to Blocked with MICROPHONE_UNAVAILABLE reason.
     *  - errorCode = "MICROPHONE_UNAVAILABLE".
     *  - recoveryAction.label = "Close Other Audio Apps".
     *  - Notification renders action button.
     *  - Notification text mentions the auto-retry interval (30 s).
     *  - State is NOT Active (no silent monitoring).
     */
    @Test
    fun microphoneUnavailableStateEmittedWithActionableGuidance() = runTest {
        val blocked = MonitoringState.Blocked(
            reason = BlockedReason.MICROPHONE_UNAVAILABLE,
            errorCode = "MICROPHONE_UNAVAILABLE",
            recoveryAction = RecoveryAction(
                label = "Close Other Audio Apps",
                deepLink = null,
            ),
        )
        stateHolder.updateState(blocked)

        val observedState = stateHolder.state.value

        // State kind
        assertThat(observedState).isInstanceOf(MonitoringState.Blocked::class.java)
        val blockedState = observedState as MonitoringState.Blocked

        // Blocked reason matches
        assertThat(blockedState.reason).isEqualTo(BlockedReason.MICROPHONE_UNAVAILABLE)

        // Machine-readable error code must match canonical string
        assertThat(blockedState.errorCode).isEqualTo("MICROPHONE_UNAVAILABLE")

        // Actionable guidance text must be non-empty
        assertThat(blockedState.recoveryAction.label).isNotEmpty()
        assertThat(blockedState.recoveryAction.label).isEqualTo("Close Other Audio Apps")

        // No deepLink needed — service auto-retries (reliability-policy.md §5.2)
        // deepLink is intentionally null here; do not assert non-null

        // Notification must render an action button (fallback to MainActivity CTA)
        val notification = notificationManager.buildNotification(blockedState)
        assertThat(notification.actions).isNotNull()
        assertThat(notification.actions).isNotEmpty()
        assertThat(notification.actions[0].actionIntent).isNotNull()

        // Notification content must surface the auto-retry message
        val content = notificationManager.buildContent(blockedState)
        assertThat(content.text).contains("Microphone unavailable")
        assertThat(content.text).contains("30 s")
        assertThat(content.actionLabel).isEqualTo("Close Other Audio Apps")

        // Silent monitoring is prohibited: state must NOT be Active
        assertThat(observedState).isNotInstanceOf(MonitoringState.Active::class.java)
    }

    // -----------------------------------------------------------------------
    // FOREGROUND_SERVICE_START_FAILED
    // -----------------------------------------------------------------------

    /**
     * Simulates [MonitoringForegroundService.runPrechecksAndStartPipeline] step 2 and step 4:
     * POST_NOTIFICATIONS denied (API 33+) or startForeground() threw an exception.
     *
     * Assertions:
     *  - State transitions to Blocked with FOREGROUND_SERVICE_START_FAILED reason.
     *  - errorCode = "FOREGROUND_SERVICE_START_FAILED".
     *  - recoveryAction.label is non-empty (deterministic remediation CTA).
     *  - Notification renders action button.
     *  - Notification content references settings remediation.
     *  - State is NOT Active (no silent monitoring).
     */
    @Test
    fun foregroundServiceStartFailedStateEmittedWithDeterministicRemediationCTA() = runTest {
        val blocked = MonitoringState.Blocked(
            reason = BlockedReason.FOREGROUND_SERVICE_START_FAILED,
            errorCode = "FOREGROUND_SERVICE_START_FAILED",
            recoveryAction = RecoveryAction(
                label = "Check Battery Settings",
                deepLink = android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            ),
        )
        stateHolder.updateState(blocked)

        val observedState = stateHolder.state.value

        // State kind
        assertThat(observedState).isInstanceOf(MonitoringState.Blocked::class.java)
        val blockedState = observedState as MonitoringState.Blocked

        // Blocked reason matches
        assertThat(blockedState.reason).isEqualTo(BlockedReason.FOREGROUND_SERVICE_START_FAILED)

        // Machine-readable error code must match canonical string
        assertThat(blockedState.errorCode).isEqualTo("FOREGROUND_SERVICE_START_FAILED")

        // Deterministic CTA label must be non-empty
        assertThat(blockedState.recoveryAction.label).isNotEmpty()

        // Deep-link to Settings must be present so the user can act
        assertThat(blockedState.recoveryAction.deepLink).isNotNull()
        assertThat(blockedState.recoveryAction.deepLink).isNotEmpty()

        // Notification must render an action button
        val notification = notificationManager.buildNotification(blockedState)
        assertThat(notification.actions).isNotNull()
        assertThat(notification.actions).isNotEmpty()
        assertThat(notification.actions[0].actionIntent).isNotNull()

        // Notification content must surface the service-start-failed message
        val content = notificationManager.buildContent(blockedState)
        assertThat(content.text).contains("Service could not start")
        assertThat(content.actionLabel).isNotNull()
        assertThat(content.actionLabel).isNotEmpty()

        // Silent monitoring is prohibited: state must NOT be Active
        assertThat(observedState).isNotInstanceOf(MonitoringState.Active::class.java)
    }

    /**
     * Variant: FOREGROUND_SERVICE_START_FAILED triggered by POST_NOTIFICATIONS denial on API 33+.
     * CTA label = "Check Notification Settings" in this path.
     */
    @Test
    fun foregroundServiceStartFailedFromNotificationPermissionHasRemediationCTA() = runTest {
        val blocked = MonitoringState.Blocked(
            reason = BlockedReason.FOREGROUND_SERVICE_START_FAILED,
            errorCode = "FOREGROUND_SERVICE_START_FAILED",
            recoveryAction = RecoveryAction(
                label = "Check Notification Settings",
                deepLink = android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            ),
        )
        stateHolder.updateState(blocked)

        val blockedState = stateHolder.state.value as MonitoringState.Blocked
        assertThat(blockedState.errorCode).isEqualTo("FOREGROUND_SERVICE_START_FAILED")
        assertThat(blockedState.recoveryAction.label).isEqualTo("Check Notification Settings")
        assertThat(blockedState.recoveryAction.deepLink).isNotNull()

        val notification = notificationManager.buildNotification(blockedState)
        assertThat(notification.actions).isNotEmpty()
    }

    // -----------------------------------------------------------------------
    // AUTO_RESUME_BLOCKED
    // -----------------------------------------------------------------------

    /**
     * Simulates [MonitoringForegroundService.handleAutoResumeBlocked]:
     * BOOT_COMPLETED received, monitoring was active, but OEM battery policy blocked restart.
     *
     * Assertions:
     *  - State transitions to Blocked with AUTO_RESUME_BLOCKED reason.
     *  - errorCode = "AUTO_RESUME_BLOCKED".
     *  - recoveryAction.label = "Resume Monitoring" (deepLink=null; falls back to MainActivity).
     *  - Notification renders action button even when deepLink=null (FIX-4 contract).
     *  - Notification content references the reboot context.
     *  - State is NOT Active (no silent monitoring).
     */
    @Test
    fun autoResumeBlockedStateEmittedWithDeterministicRemediationCTA() = runTest {
        val blocked = MonitoringState.Blocked(
            reason = BlockedReason.AUTO_RESUME_BLOCKED,
            errorCode = "AUTO_RESUME_BLOCKED",
            recoveryAction = RecoveryAction(
                label = "Resume Monitoring",
                deepLink = null,
            ),
        )
        stateHolder.updateState(blocked)

        val observedState = stateHolder.state.value

        // State kind
        assertThat(observedState).isInstanceOf(MonitoringState.Blocked::class.java)
        val blockedState = observedState as MonitoringState.Blocked

        // Blocked reason matches
        assertThat(blockedState.reason).isEqualTo(BlockedReason.AUTO_RESUME_BLOCKED)

        // Machine-readable error code must match canonical string
        assertThat(blockedState.errorCode).isEqualTo("AUTO_RESUME_BLOCKED")

        // Deterministic CTA label must be non-empty
        assertThat(blockedState.recoveryAction.label).isNotEmpty()
        assertThat(blockedState.recoveryAction.label).isEqualTo("Resume Monitoring")

        // deepLink=null is valid for AUTO_RESUME_BLOCKED: CTA launches MainActivity instead.
        // The notification builder must NOT suppress the action button when deepLink=null.
        val notification = notificationManager.buildNotification(blockedState)
        assertThat(notification.actions).isNotNull()
        assertThat(notification.actions).isNotEmpty()
        assertThat(notification.actions[0].actionIntent).isNotNull()

        // Notification content must surface the reboot/resume message
        val content = notificationManager.buildContent(blockedState)
        assertThat(content.text).contains("Monitoring stopped after reboot")
        assertThat(content.text).contains("tap to resume")
        assertThat(content.actionLabel).isEqualTo("Resume Monitoring")

        // Silent monitoring is prohibited: state must NOT be Active
        assertThat(observedState).isNotInstanceOf(MonitoringState.Active::class.java)
    }

    // -----------------------------------------------------------------------
    // Cross-cutting: all four error codes produce non-silent notifications
    // -----------------------------------------------------------------------

    /**
     * Parameterised sweep: every [BlockedReason] must result in a notification with at least
     * one action and a non-empty title/text — no blocked state is allowed to be silent.
     */
    @Test
    fun allBlockedReasonsProduceNonSilentNotifications() = runTest {
        data class Case(
            val reason: BlockedReason,
            val errorCode: String,
            val label: String,
            val deepLink: String?,
        )

        val cases = listOf(
            Case(
                BlockedReason.PERMISSION_DENIED_AUDIO,
                "PERMISSION_DENIED_AUDIO",
                "Grant Permission",
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            ),
            Case(
                BlockedReason.MICROPHONE_UNAVAILABLE,
                "MICROPHONE_UNAVAILABLE",
                "Close Other Audio Apps",
                null,
            ),
            Case(
                BlockedReason.FOREGROUND_SERVICE_START_FAILED,
                "FOREGROUND_SERVICE_START_FAILED",
                "Check Battery Settings",
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            ),
            Case(
                BlockedReason.AUTO_RESUME_BLOCKED,
                "AUTO_RESUME_BLOCKED",
                "Resume Monitoring",
                null,
            ),
        )

        for (case in cases) {
            val blocked = MonitoringState.Blocked(
                reason = case.reason,
                errorCode = case.errorCode,
                recoveryAction = RecoveryAction(
                    label = case.label,
                    deepLink = case.deepLink,
                ),
            )
            stateHolder.updateState(blocked)

            val state = stateHolder.state.value as MonitoringState.Blocked

            // Error code matches canonical string
            assertWithMessage("errorCode for ${case.reason}")
                .that(state.errorCode)
                .isEqualTo(case.errorCode)

            // CTA label is non-empty
            assertWithMessage("recoveryAction.label for ${case.reason}")
                .that(state.recoveryAction.label)
                .isNotEmpty()

            // Notification has at least one action button
            val notification = notificationManager.buildNotification(blocked)
            assertWithMessage("notification.actions for ${case.reason}")
                .that(notification.actions)
                .isNotEmpty()

            // Notification content text is non-empty
            val content = notificationManager.buildContent(blocked)
            assertWithMessage("notification text for ${case.reason}")
                .that(content.text)
                .isNotEmpty()
            assertWithMessage("notification title for ${case.reason}")
                .that(content.title)
                .isNotEmpty()
        }
    }
}
