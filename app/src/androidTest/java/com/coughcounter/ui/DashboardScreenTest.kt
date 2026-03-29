package com.coughcounter.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onChildAt
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.coughcounter.TestActivity
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.CoughSource
import com.coughcounter.domain.EventType
import com.coughcounter.ui.navigation.AppNavigation
import com.coughcounter.ui.theme.CoughCounterTheme
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Instrumented Compose UI tests for [com.coughcounter.ui.dashboard.DashboardScreen].
 *
 * Uses [HiltAndroidTest] + [TestDataModule] (via @TestInstallIn) to replace the real
 * [com.coughcounter.data.repository.CoughRepository] with [FakeCoughRepository], and
 * [TestMonitoringModule] to replace the real [com.coughcounter.monitoring.MonitoringController]
 * with [FakeMonitoringController].
 *
 * No real AudioRecord, foreground service, or mic permission is involved.
 *
 * Run with:  ./gradlew connectedAndroidTest
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class DashboardScreenTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<TestActivity>()

    private val fakeRepo: FakeCoughRepository
        get() = TestDataModule.fakeCoughRepository

    private val fakeMonitoring: FakeMonitoringController
        get() = TestMonitoringModule.fakeMonitoringController

    private val todayStr: String
        get() = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

    @Before
    fun setUp() {
        hiltRule.inject()
        fakeRepo.reset()
        fakeMonitoring.reset()
        composeTestRule.setContent {
            CoughCounterTheme {
                AppNavigation()
            }
        }
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    private fun makeEvent(
        id: String,
        eventType: EventType,
    ) = CoughEvent(
        id = id,
        detectedAtEpochMs = todayEpochMs(),
        localDate = todayStr,
        source = CoughSource.AUTO,
        confidence = 0.9f,
        note = null,
        eventType = eventType,
        isDeleted = false,
        updatedAtEpochMs = System.currentTimeMillis(),
    )

    private fun todayEpochMs(): Long =
        LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() + 3_600_000L

    // ── Test 1: all counts are 0 with empty repository ─────────────────────────

    @Test
    fun countsShowZeroOnFreshStart() {
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("total_count").assertTextEquals("Total: 0")
        composeTestRule.onNodeWithTag("cough_count", useUnmergedTree = true)
            .onChildAt(0).assertTextEquals("0")
        composeTestRule.onNodeWithTag("throat_clear_count", useUnmergedTree = true)
            .onChildAt(0).assertTextEquals("0")
    }

    // ── Test 2: cough count increments when COUGH events inserted ──────────────

    @Test
    fun coughCountIncrementWhenEventsInserted() {
        fakeRepo.setEvents(
            listOf(
                makeEvent("cough-1", EventType.COUGH),
                makeEvent("cough-2", EventType.COUGH),
                makeEvent("cough-3", EventType.COUGH),
            ),
        )
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("cough_count", useUnmergedTree = true)
            .onChildAt(0).assertTextEquals("3")
        composeTestRule.onNodeWithTag("total_count").assertTextEquals("Total: 3")
    }

    // ── Test 3: throat-clear count increments when THROAT_CLEAR events inserted ─

    @Test
    fun throatClearCountIncrementWhenEventsInserted() {
        fakeRepo.setEvents(
            listOf(
                makeEvent("tc-1", EventType.THROAT_CLEAR),
                makeEvent("tc-2", EventType.THROAT_CLEAR),
            ),
        )
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("throat_clear_count", useUnmergedTree = true)
            .onChildAt(0).assertTextEquals("2")
        composeTestRule.onNodeWithTag("cough_count", useUnmergedTree = true)
            .onChildAt(0).assertTextEquals("0")
        composeTestRule.onNodeWithTag("total_count").assertTextEquals("Total: 2")
    }

    // ── Test 4: mixed event types display the correct individual and total counts

    @Test
    fun mixedCountsDisplayCorrectly() {
        fakeRepo.setEvents(
            listOf(
                makeEvent("c-1", EventType.COUGH),
                makeEvent("c-2", EventType.COUGH),
                makeEvent("tc-1", EventType.THROAT_CLEAR),
            ),
        )
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("cough_count", useUnmergedTree = true)
            .onChildAt(0).assertTextEquals("2")
        composeTestRule.onNodeWithTag("throat_clear_count", useUnmergedTree = true)
            .onChildAt(0).assertTextEquals("1")
        composeTestRule.onNodeWithTag("total_count").assertTextEquals("Total: 3")
    }

    // ── Test 5: status chip shows "Monitoring stopped" before any toggle press ──

    @Test
    fun monitoringStatusChipShowsStoppedInitially() {
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("monitoring_status_chip").assertIsDisplayed()
        composeTestRule.onNodeWithText("Monitoring stopped").assertIsDisplayed()
    }

    // ── Test 6: tapping View History navigates to the History screen ────────────

    @Test
    fun viewHistoryButtonNavigatesToHistoryScreen() {
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("view_history_button").performClick()
        composeTestRule.waitForIdle()

        // date_selector is always visible on HistoryScreen regardless of event count
        composeTestRule.onNodeWithTag("date_selector").assertIsDisplayed()
    }
}
