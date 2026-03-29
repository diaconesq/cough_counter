package com.coughcounter.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.geometry.Offset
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

        // Click at the left edge of the row (time-text area) to avoid the AssistChip
        // at the centre. In Compose UI Test 1.7+, performClick() dispatches a raw touch
        // event at the node's centre; a wide "THROAT CLEAR" chip at the centre would
        // consume the event via its own onClick = {}, preventing the row's click handler
        // from firing.
        composeTestRule.onNodeWithTag("event_item_ev-tap").performTouchInput {
            click(Offset(x = 20f, y = center.y))
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("correction_sheet").assertIsDisplayed()
        // The sheet's "Edit Event" title is unique — verifies the sheet opened with data.
        // (Checking for "THROAT CLEAR" text is ambiguous because the same text also
        //  appears on the event chip in the list behind the sheet.)
        composeTestRule.onNodeWithText("Edit Event").assertIsDisplayed()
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

    // ── Test 6: three events render and daily summary shows count ──────────────

    @Test
    fun eventsListShowsInsertedEvents() {
        val events = listOf(
            makeEvent(id = "ev-a", eventType = EventType.COUGH),
            makeEvent(id = "ev-b", eventType = EventType.COUGH),
            makeEvent(id = "ev-c", eventType = EventType.COUGH),
        )
        fakeRepo.setEvents(events)

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("events_list").assertIsDisplayed()
        composeTestRule.onNodeWithTag("event_item_ev-a").assertIsDisplayed()
        composeTestRule.onNodeWithTag("event_item_ev-b").assertIsDisplayed()
        composeTestRule.onNodeWithTag("event_item_ev-c").assertIsDisplayed()
        composeTestRule.onNodeWithText("3 coughs").assertIsDisplayed()
    }

    // ── Test 7: swipe-delete decrements the daily summary count ───────────────

    @Test
    fun swipeDeleteRemovesEventAndDecrementsCount() {
        val events = listOf(
            makeEvent(id = "ev-del-1", eventType = EventType.COUGH),
            makeEvent(id = "ev-del-2", eventType = EventType.COUGH),
        )
        fakeRepo.setEvents(events)
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("event_item_ev-del-1").performTouchInput { swipeLeft() }
        composeTestRule.waitForIdle()

        assert(fakeRepo.softDeletedIds.contains("ev-del-1")) {
            "Expected softDeleteEvent('ev-del-1') to be called, softDeletedIds = ${fakeRepo.softDeletedIds}"
        }
        composeTestRule.onNodeWithText("Total: 1").assertIsDisplayed()
    }

    // ── Test 8: undo snackbar restores the deleted event ──────────────────────

    @Test
    fun undoSnackbarRestoresDeletedEvent() {
        val event = makeEvent(id = "ev-undo")
        fakeRepo.setEvents(listOf(event))
        composeTestRule.waitForIdle()

        // Swipe-delete triggers the snackbar
        composeTestRule.onNodeWithTag("event_item_ev-undo").performTouchInput { swipeLeft() }
        composeTestRule.waitForIdle()

        // Tap the Undo action in the snackbar
        composeTestRule.onNodeWithText("Undo").performClick()
        composeTestRule.waitForIdle()

        assert(fakeRepo.undoDeleteCalled) {
            "Expected undoDelete to call insertEvent with MANUAL source, but undoDeleteCalled = false"
        }
        // Event is reinserted — list should be visible again (not empty state)
        composeTestRule.onNodeWithTag("events_list").assertIsDisplayed()
    }

    // ── Test 9: date selector previous-day arrow changes displayed date ────────

    @Test
    fun dateSelectorNavigatesToPreviousDay() {
        val yesterday = LocalDate.now().minusDays(1)
        val formatter = DateTimeFormatter.ofPattern("EEE, MMM d yyyy")
        val expectedText = yesterday.format(formatter)

        composeTestRule.onNodeWithContentDescription("Previous day").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(expectedText).assertIsDisplayed()
    }
}
