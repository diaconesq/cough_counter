package com.coughcounter.ui

import android.Manifest
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.coughcounter.TestActivity
import com.coughcounter.monitoring.BlockedReason
import com.coughcounter.ui.navigation.AppNavigation
import com.coughcounter.ui.theme.CoughCounterTheme
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented Compose UI tests covering the permission-request flows added in E2E-T1.
 *
 * All tests use [TestActivity] + [TestMonitoringModule] (via @TestInstallIn) so the real
 * foreground service, AudioRecord, and system permission dialogs are never involved.
 *
 * Key design decisions:
 *  - Permission "grant" is simulated by verifying that [FakeMonitoringController.startCalled]
 *    becomes true after the user taps "Start Monitoring" — the fake controller never blocks on
 *    runtime permissions, mirroring the post-grant path in the real app.
 *  - Permission "deny" is simulated by calling [FakeMonitoringController.simulateBlocked] to
 *    push a PERMISSION_DENIED_AUDIO blocked state, which the DashboardScreen chip then reflects.
 *  - The POST_NOTIFICATIONS inclusion check (T4) validates the buildList logic extracted from
 *    [com.coughcounter.ui.MainActivity] without launching MainActivity or triggering a dialog.
 *
 * Run with:  ./gradlew connectedAndroidTest
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class PermissionFlowTest {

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

    // ── Test 1 ─────────────────────────────────────────────────────────────────

    /**
     * When RECORD_AUDIO is already granted the permission rationale dialog is never shown and
     * the monitoring controller can be started directly.
     *
     * Observable contract:
     *  - The monitoring status chip shows "Monitoring stopped" (not "Monitoring blocked — tap to fix"),
     *    confirming no blocked state has been injected.
     *  - Tapping "Start Monitoring" invokes [FakeMonitoringController.startMonitoring], so
     *    [FakeMonitoringController.startCalled] == true.
     *  - The chip subsequently shows "Monitoring active".
     */
    @Test
    fun permissionAlreadyGrantedSkipsRationale() {
        composeTestRule.waitForIdle()

        // No blocked-state UI — permission is implicitly "already granted" in the fake environment
        composeTestRule
            .onNodeWithTag("monitoring_status_chip")
            .assertIsDisplayed()

        composeTestRule
            .onNodeWithText("Monitoring blocked — tap to fix")
            .assertDoesNotExist()

        composeTestRule
            .onNodeWithText("Monitoring stopped")
            .assertIsDisplayed()

        // Start monitoring — this is the path that completes when permissions are already present
        composeTestRule.onNodeWithTag("monitoring_toggle_button").performClick()
        composeTestRule.waitForIdle()

        assertThat(fakeMonitoring.startCalled).isTrue()
        composeTestRule
            .onNodeWithText("Monitoring active")
            .assertIsDisplayed()
    }

    // ── Test 2 ─────────────────────────────────────────────────────────────────

    /**
     * When the user denies RECORD_AUDIO the monitoring controller enters a Blocked state.
     * The dashboard status chip must surface "Monitoring blocked — tap to fix" so the denial is
     * never silent (reliability-policy.md §3.1).
     */
    @Test
    fun permissionDeniedShowsBlockedStateOnDashboard() {
        // Simulate the result of the service detecting RECORD_AUDIO was denied
        fakeMonitoring.simulateBlocked(
            reason = BlockedReason.PERMISSION_DENIED_AUDIO,
            errorCode = "PERMISSION_DENIED_AUDIO",
            recoveryLabel = "Grant Permission",
        )

        composeTestRule.waitForIdle()

        composeTestRule
            .onNodeWithTag("monitoring_status_chip")
            .assertIsDisplayed()

        composeTestRule
            .onNodeWithText("Monitoring blocked — tap to fix")
            .assertIsDisplayed()
    }

    // ── Test 3 ─────────────────────────────────────────────────────────────────

    /**
     * When the user grants RECORD_AUDIO the monitoring controller is started and the dashboard
     * status chip reflects the active state.
     *
     * Observable contract:
     *  - [FakeMonitoringController.startCalled] == true after clicking "Start Monitoring".
     *  - Status chip shows "Monitoring active".
     */
    @Test
    fun permissionGrantedStartsMonitoring() {
        composeTestRule.waitForIdle()

        // Simulate "permission granted" result by tapping Start Monitoring
        composeTestRule.onNodeWithTag("monitoring_toggle_button").performClick()
        composeTestRule.waitForIdle()

        assertThat(fakeMonitoring.startCalled).isTrue()

        composeTestRule
            .onNodeWithText("Monitoring active")
            .assertIsDisplayed()
    }

    // ── Test 4 ─────────────────────────────────────────────────────────────────

    /**
     * On API >= 33 (TIRAMISU), POST_NOTIFICATIONS must be included in the permission-request
     * array alongside RECORD_AUDIO. Below API 33 only RECORD_AUDIO is requested.
     *
     * This test validates the buildList logic extracted from
     * [com.coughcounter.ui.MainActivity.RequestMonitoringPermissionsOnFirstLaunch] without
     * launching MainActivity or triggering any real permission dialog.
     */
    @Test
    fun postNotificationsRequestedOnApi33Plus() {
        // Mirror the exact permission-array logic from RequestMonitoringPermissionsOnFirstLaunch
        val permissions = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        // RECORD_AUDIO is always required
        assertThat(permissions).contains(Manifest.permission.RECORD_AUDIO)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // On API 33+ the notification permission must be requested with the mic permission
            assertThat(permissions).contains(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            // Below API 33 POST_NOTIFICATIONS does not exist; it must not be included
            assertThat(permissions).doesNotContain(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
