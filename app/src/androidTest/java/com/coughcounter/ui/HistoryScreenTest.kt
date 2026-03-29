package com.coughcounter.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.CoughSource
import com.coughcounter.domain.EventType
import com.coughcounter.ui.history.HistoryScreen
import com.coughcounter.ui.theme.CoughCounterTheme
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import com.coughcounter.TestActivity
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Instrumented UI tests for [HistoryScreen].
 *
 * Uses [HiltAndroidTest] + [TestDataModule] (via @TestInstallIn) to replace the real
 * [com.coughcounter.data.repository.CoughRepository] with [FakeCoughRepository].
 *
 * Run with:  ./gradlew connectedAndroidTest
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class HistoryScreenTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<TestActivity>()

    private val fakeRepo: FakeCoughRepository
        get() = TestDataModule.fakeCoughRepository

    private val todayStr: String
        get() = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

    @Before
    fun setUp() {
        hiltRule.inject()
        fakeRepo.reset()
        composeTestRule.setContent {
            CoughCounterTheme {
                HistoryScreen()
            }
        }
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    private fun makeEvent(
        id: String = "event-1",
        epochMs: Long = todayEpochMs(),
        eventType: EventType = EventType.COUGH,
        note: String? = null,
    ) = CoughEvent(
        id = id,
        detectedAtEpochMs = epochMs,
        localDate = todayStr,
        source = CoughSource.AUTO,
        confidence = 0.9f,
        note = note,
        eventType = eventType,
        isDeleted = false,
        updatedAtEpochMs = System.currentTimeMillis(),
    )

    private fun todayEpochMs(): Long =
        LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() + 3_600_000L

    // ── Test 1: events list renders for a date with events ─────────────────────

    @Test
    fun eventsList_rendersForDateWithEvents() {
        val event = makeEvent(id = "ev-1", eventType = EventType.COUGH)
        fakeRepo.setEvents(listOf(event))

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("events_list").assertIsDisplayed()
        composeTestRule.onNodeWithTag("event_item_ev-1").assertIsDisplayed()
    }

    // ── Test 2: empty state renders when no events exist ───────────────────────

    @Test
    fun emptyState_rendersWhenNoEventsExist() {
        // No events seeded — fakeRepo already reset

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("empty_state").assertIsDisplayed()
        composeTestRule.onNodeWithText("No events recorded for this day").assertIsDisplayed()
    }

    // ── Test 3: swipe-to-delete triggers repository.softDeleteEvent ────────────

    @Test
    fun swipeLeft_callsSoftDeleteEvent() {
        val event = makeEvent(id = "ev-swipe")
        fakeRepo.setEvents(listOf(event))
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("event_item_ev-swipe").performTouchInput {
            swipeLeft()
        }
        composeTestRule.waitForIdle()

        assert(fakeRepo.softDeletedIds.contains("ev-swipe")) {
            "Expected softDeleteEvent('ev-swipe') to be called, but softDeletedIds = ${fakeRepo.softDeletedIds}"
        }
    }

    // ── Test 4: tap on event opens correction sheet with correct data ──────────

    @Test
    fun tapOnEvent_opensCorrectionSheetWithData() {
        val event = makeEvent(id = "ev-tap", eventType = EventType.THROAT_CLEAR, note = "test note")
        fakeRepo.setEvents(listOf(event))
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("event_item_ev-tap").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("correction_sheet").assertIsDisplayed()
        // Event-type label is rendered in the sheet
        composeTestRule.onNodeWithText("THROAT CLEAR").assertIsDisplayed()
    }

    // ── Test 5: save in correction sheet triggers repository update ────────────

    @Test
    fun saveInCorrectionSheet_triggersRepositoryUpdate() {
        val event = makeEvent(id = "ev-save")
        fakeRepo.setEvents(listOf(event))
        composeTestRule.waitForIdle()

        // Open the correction sheet
        composeTestRule.onNodeWithTag("event_item_ev-save").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("correction_sheet").assertIsDisplayed()

        // Tap Save without modifying the time (no timestamp change → editNote path)
        composeTestRule.onNodeWithTag("save_button").performClick()
        composeTestRule.waitForIdle()

        // editNote should be called (newTimestampMs == null path in updateEvent)
        assert(fakeRepo.editedNotes.any { it.first == "ev-save" }) {
            "Expected editNote('ev-save', ...) to be called, editedNotes = ${fakeRepo.editedNotes}"
        }
    }
}
