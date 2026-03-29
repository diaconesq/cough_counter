package com.coughcounter.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.coughcounter.TestActivity
import com.coughcounter.monitoring.BlockedReason
import com.coughcounter.monitoring.MonitoringState
import com.coughcounter.monitoring.RecoveryAction
import com.coughcounter.ui.navigation.AppNavigation
import com.coughcounter.ui.theme.CoughCounterTheme
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Dashboard UI tests verifying that [com.coughcounter.ui.dashboard.DashboardScreen] correctly
 * reflects all four [BlockedReason] states emitted by [FakeMonitoringController].
 *
 * These tests complement [com.coughcounter.integration.BlockedStateTest] which targets the
 * service/notification layer. Here we verify the Compose UI layer: status chip text and the
 * start/stop toggle CTA for each monitoring state.
 *
 * Text strings are sourced directly from DashboardScreen.kt:
 *  - Active  → "Monitoring active"
 *  - Blocked → "Monitoring blocked — tap to fix"
 *  - Stopped → "Monitoring stopped"
 *  - Toggle (non-active) → "Start Monitoring"
 *  - Toggle (active)     → "Stop Monitoring"
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class BlockedStateDashboardTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<TestActivity>()

    private val fakeMonitoring: FakeMonitoringController
        get() = TestMonitoringModule.fakeMonitoringController

    @Before
    fun setUp() {
        hiltRule.inject()
        fakeMonitoring.reset()
        composeTestRule.setContent {
            CoughCounterTheme {
                AppNavigation()
            }
        }
    }

    // ── Blocked: PERMISSION_DENIED_AUDIO ──────────────────────────────────────

    /**
     * Emitting Blocked(PERMISSION_DENIED_AUDIO) must show the blocked chip text and the
     * "Start Monitoring" CTA (the toggle is shown for all non-active states).
     */
    @Test
    fun blockedPermissionDeniedShowsChipAndCTA() {
        fakeMonitoring.setState(
            MonitoringState.Blocked(
                reason = BlockedReason.PERMISSION_DENIED_AUDIO,
                errorCode = "ERR_PERM_AUDIO",
                recoveryAction = RecoveryAction(label = "Grant Permission", deepLink = "app-settings://"),
            ),
        )
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("monitoring_status_chip").assertIsDisplayed()
        composeTestRule.onNodeWithText("Monitoring blocked — tap to fix").assertIsDisplayed()
        composeTestRule.onNodeWithTag("monitoring_toggle_button").assertIsDisplayed()
        composeTestRule.onNodeWithText("Start Monitoring").assertIsDisplayed()
    }

    // ── Blocked: MICROPHONE_UNAVAILABLE ───────────────────────────────────────

    @Test
    fun blockedMicUnavailableShowsChip() {
        fakeMonitoring.setState(
            MonitoringState.Blocked(
                reason = BlockedReason.MICROPHONE_UNAVAILABLE,
                errorCode = "ERR_MIC_UNAVAILABLE",
                recoveryAction = RecoveryAction(label = "Waiting for mic", deepLink = null),
            ),
        )
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("monitoring_status_chip").assertIsDisplayed()
        composeTestRule.onNodeWithText("Monitoring blocked — tap to fix").assertIsDisplayed()
    }

    // ── Blocked: FOREGROUND_SERVICE_START_FAILED ──────────────────────────────

    @Test
    fun blockedFgsStartFailedShowsChip() {
        fakeMonitoring.setState(
            MonitoringState.Blocked(
                reason = BlockedReason.FOREGROUND_SERVICE_START_FAILED,
                errorCode = "ERR_FGS_START",
                recoveryAction = RecoveryAction(label = "Open Settings", deepLink = "app-settings://"),
            ),
        )
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("monitoring_status_chip").assertIsDisplayed()
        composeTestRule.onNodeWithText("Monitoring blocked — tap to fix").assertIsDisplayed()
    }

    // ── Blocked: AUTO_RESUME_BLOCKED ──────────────────────────────────────────

    @Test
    fun blockedAutoResumeShowsChip() {
        fakeMonitoring.setState(
            MonitoringState.Blocked(
                reason = BlockedReason.AUTO_RESUME_BLOCKED,
                errorCode = "ERR_AUTO_RESUME",
                recoveryAction = RecoveryAction(label = "Resume Monitoring", deepLink = null),
            ),
        )
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("monitoring_status_chip").assertIsDisplayed()
        composeTestRule.onNodeWithText("Monitoring blocked — tap to fix").assertIsDisplayed()
        composeTestRule.onNodeWithTag("monitoring_toggle_button").assertIsDisplayed()
        composeTestRule.onNodeWithText("Start Monitoring").assertIsDisplayed()
    }

    // ── Active state ──────────────────────────────────────────────────────────

    @Test
    fun activeStateShowsActiveChip() {
        fakeMonitoring.startMonitoring()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("monitoring_status_chip").assertIsDisplayed()
        composeTestRule.onNodeWithText("Monitoring active").assertIsDisplayed()
        composeTestRule.onNodeWithTag("monitoring_toggle_button").assertIsDisplayed()
        composeTestRule.onNodeWithText("Stop Monitoring").assertIsDisplayed()
    }

    // ── Stopped state ─────────────────────────────────────────────────────────

    @Test
    fun stoppedStateShowsStoppedChipAndStartButton() {
        fakeMonitoring.stopMonitoring()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("monitoring_status_chip").assertIsDisplayed()
        composeTestRule.onNodeWithText("Monitoring stopped").assertIsDisplayed()
        composeTestRule.onNodeWithTag("monitoring_toggle_button").assertIsDisplayed()
        composeTestRule.onNodeWithText("Start Monitoring").assertIsDisplayed()
    }
}
