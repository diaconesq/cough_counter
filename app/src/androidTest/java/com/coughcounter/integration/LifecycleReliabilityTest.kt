package com.coughcounter.integration

import android.content.Context
import android.content.SharedPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.coughcounter.data.db.CoughCounterDatabase
import com.coughcounter.data.model.CoughSource
import com.coughcounter.data.repository.CoughRepositoryImpl
import com.coughcounter.data.repository.DatabaseTransactionRunner
import com.coughcounter.detection.DetectionCoordinator
import com.coughcounter.detection.DetectionEvent
import com.coughcounter.detection.DetectionZone
import com.coughcounter.detection.FeatureExtractor
import com.coughcounter.domain.EventType
import com.coughcounter.monitoring.BlockedReason
import com.coughcounter.monitoring.MonitoringForegroundService.Companion.PREF_FILE
import com.coughcounter.monitoring.MonitoringForegroundService.Companion.PREF_LAST_RUNNING_TIME
import com.coughcounter.monitoring.MonitoringForegroundService.Companion.PREF_MONITORING_WAS_ACTIVE
import com.coughcounter.monitoring.MonitoringState
import com.coughcounter.monitoring.MonitoringStateHolder
import com.coughcounter.monitoring.RecoveryAction
import com.coughcounter.monitoring.RecoveryEvent
import com.coughcounter.monitoring.RecoveryEventEmitter
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Lifecycle reliability tests: simulate service restart and verify full pipeline recovery.
 *
 * These tests verify the recovery story for the [com.coughcounter.monitoring.MonitoringForegroundService]
 * without starting a real Android Service — instead they exercise:
 *
 *  - [MonitoringStateHolder]  — state-machine transitions across restarts
 *  - [RecoveryEventEmitter]   — gap-detection and emission logic
 *  - [DetectionCoordinator]   — pipeline re-connection after fake restart via
 *                               [FakeAudioCaptureEngine] + [FakeCoughDetector]
 *  - [CoughRepositoryImpl]    — event persistence resumes correctly post-restart
 *  - [SharedPreferences]      — PREF_MONITORING_WAS_ACTIVE / PREF_LAST_RUNNING_TIME bookkeeping
 *
 * No Hilt DI: all dependencies are wired manually so the tests are hermetic.
 *
 * @see MonitoringIntegrationTest — for baseline pipeline and recovery tests
 * @see BlockedStateTest          — for blocked-state emission and notification contract
 */
@ExperimentalCoroutinesApi
@RunWith(AndroidJUnit4::class)
class LifecycleReliabilityTest {

    // -----------------------------------------------------------------------
    // Infrastructure
    // -----------------------------------------------------------------------

    private lateinit var db: CoughCounterDatabase
    private lateinit var repository: CoughRepositoryImpl
    private lateinit var stateHolder: MonitoringStateHolder
    private lateinit var recoveryEmitter: RecoveryEventEmitter
    private lateinit var prefs: SharedPreferences
    private lateinit var context: Context
    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, CoughCounterDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val transactionRunner = DatabaseTransactionRunner(db)
        repository = CoughRepositoryImpl(
            coughEventDao = db.coughEventDao(),
            dailyCountDao = db.dailyCountDao(),
            transactionRunner = transactionRunner,
        )
        stateHolder = MonitoringStateHolder()
        recoveryEmitter = RecoveryEventEmitter()
        prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
    }

    @After
    fun teardown() {
        db.close()
        prefs.edit().clear().commit()
    }

    // -----------------------------------------------------------------------
    // Helper
    // -----------------------------------------------------------------------

    private fun buildDetectionEvent(
        type: EventType = EventType.COUGH,
        onsetTimeS: Float = 1.0f,
        endTimeS: Float = 1.35f,
    ): DetectionEvent =
        DetectionEvent(
            onsetTimeS = onsetTimeS,
            peakTimeS = onsetTimeS + 0.15f,
            endTimeS = endTimeS,
            durationMs = (endTimeS - onsetTimeS) * 1000f,
            onsetRiseMs = 80f,
            peakSnrDb = 12.0f,
            peakFlux = 0.45f,
            peakBer = 0.30f,
            confidence = 0.75f,
            zone = DetectionZone.ACCEPT,
            type = type,
            noiseFloorDb = -42.0f,
            merged = false,
            replacesId = null,
        )

    // -----------------------------------------------------------------------
    // Test 1: Active → Restart → Active state transition
    // -----------------------------------------------------------------------

    /**
     * Simulates a service lifecycle: Active state → simulated OS kill (cancelPipeline) →
     * restart (new pipeline wired) → Active state restored.
     *
     * Verification:
     *  - State starts Stopped (initial).
     *  - After "start" it becomes Active.
     *  - After simulated kill, state transitions to Stopped momentarily.
     *  - After simulated restart, state returns to Active.
     *  - MonitoringStateHolder reflects the transition without loss.
     */
    @Test
    fun lifecycleActiveRestartActiveStateTransition() = testScope.runTest {
        // Initial state is Stopped
        assertThat(stateHolder.state.value).isInstanceOf(MonitoringState.Stopped::class.java)

        // Simulate service start: transition to Active
        stateHolder.updateState(MonitoringState.Active)
        prefs.edit().putBoolean(PREF_MONITORING_WAS_ACTIVE, true).commit()
        prefs.edit().putLong(PREF_LAST_RUNNING_TIME, System.currentTimeMillis()).commit()
        assertThat(stateHolder.state.value).isInstanceOf(MonitoringState.Active::class.java)

        // Simulate OS kill: service is destroyed, state reflects Stopped
        stateHolder.updateState(MonitoringState.Stopped)
        assertThat(stateHolder.state.value).isInstanceOf(MonitoringState.Stopped::class.java)

        // Simulate START_STICKY restart: new service recreated
        // PREF_MONITORING_WAS_ACTIVE is still true (written before kill)
        val wasActive = prefs.getBoolean(PREF_MONITORING_WAS_ACTIVE, false)
        assertThat(wasActive).isTrue()

        // Restart completes — transition back to Active
        stateHolder.updateState(MonitoringState.Active)
        prefs.edit().putLong(PREF_LAST_RUNNING_TIME, System.currentTimeMillis()).commit()
        assertThat(stateHolder.state.value).isInstanceOf(MonitoringState.Active::class.java)
    }

    // -----------------------------------------------------------------------
    // Test 2: Recovery event emitted with non-zero gap on restart
    // -----------------------------------------------------------------------

    /**
     * Simulates [MonitoringForegroundService.checkAndEmitRecovery] on START_STICKY restart.
     *
     * Verification:
     *  - [RecoveryEvent] is emitted.
     *  - [RecoveryEvent.estimatedGapMs] > 0 (service was dormant).
     *  - [RecoveryEvent.restartedAtMs] > 0 (timestamp is valid).
     *  - PREF_MONITORING_WAS_ACTIVE was true (triggering condition).
     */
    @Test
    fun recoveryEventEmittedWithNonZeroGapOnRestart() = testScope.runTest {
        val gapMs = 8_000L
        val lastRunningMs = System.currentTimeMillis() - gapMs

        prefs.edit()
            .putBoolean(PREF_MONITORING_WAS_ACTIVE, true)
            .putLong(PREF_LAST_RUNNING_TIME, lastRunningMs)
            .commit()

        val recoveredEvents = mutableListOf<RecoveryEvent>()
        val collectJob = launch {
            recoveryEmitter.recoveryFlow.take(1).toList(recoveredEvents)
        }

        // Ensure the collector coroutine is subscribed before emitting
        // (StandardTestDispatcher does not start launched coroutines until advanced)
        advanceUntilIdle()

        // Replicate MonitoringForegroundService.checkAndEmitRecovery() logic
        val wasActive = prefs.getBoolean(PREF_MONITORING_WAS_ACTIVE, false)
        if (wasActive) {
            val nowMs = System.currentTimeMillis()
            val storedLastMs = prefs.getLong(PREF_LAST_RUNNING_TIME, nowMs)
            val estimatedGap = maxOf(0L, nowMs - storedLastMs)
            recoveryEmitter.tryEmit(RecoveryEvent(restartedAtMs = nowMs, estimatedGapMs = estimatedGap))
        }

        advanceUntilIdle()

        assertThat(recoveredEvents).hasSize(1)
        assertThat(recoveredEvents[0].estimatedGapMs).isGreaterThan(0L)
        assertThat(recoveredEvents[0].restartedAtMs).isGreaterThan(0L)
        // Gap should approximate the 8 s we set (allow generous tolerance for test timing)
        assertThat(recoveredEvents[0].estimatedGapMs).isAtLeast(gapMs - 500L)

        collectJob.cancel()
    }

    // -----------------------------------------------------------------------
    // Test 3: Pipeline reconnection — events flow after simulated restart
    // -----------------------------------------------------------------------

    /**
     * Verifies that after a simulated service restart, a **new** [DetectionCoordinator] instance
     * (with a fresh [FakeAudioCaptureEngine] and [FakeCoughDetector]) can immediately resume
     * collecting events and persisting them to the repository.
     *
     * This is the core pipeline-recovery contract (reliability-policy.md §2.4):
     * after START_STICKY recreation the pipeline must reconnect without requiring a user action.
     *
     * Verification:
     *  - Phase 1 (pre-restart): 2 events detected and persisted.
     *  - Phase 2 (post-restart): 1 more event detected and persisted.
     *  - Total persisted events = 3 (pipeline recovered cleanly; no double-counting).
     */
    @Test
    fun pipelineReconnectsAndPersistsEventsAfterSimulatedRestart() = runTest(UnconfinedTestDispatcher()) {
        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

        // --- Phase 1: Pre-restart pipeline ---
        val fake1 = buildFakePipelinePair()

        val pipelineJob1 = launch(start = CoroutineStart.UNDISPATCHED) {
            fake1.coordinator.detectionFlow().collect { event ->
                repository.insertEvent(
                    detectedAtEpochMs = System.currentTimeMillis(),
                    source = CoughSource.AUTO,
                    confidence = event.confidence,
                    eventType = event.type,
                ).getOrThrow() // surface any silent insert failure
            }
        }

        // Inject 2 events through the first pipeline.
        // Use non-overlapping time windows so the anti-duplicate suppression
        // window (1 000 ms after each event's end) is not triggered.
        // Event 1: onset=1.0 s, end=1.35 s → suppression window expires at 2.35 s
        // Event 2: onset=4.0 s — 2 650 ms gap > 1 800 ms (suppress+merge), emitted clean
        fake1.detector.scheduleEvent(buildDetectionEvent(EventType.COUGH))
        fake1.detector.scheduleEvent(buildDetectionEvent(EventType.THROAT_CLEAR, onsetTimeS = 4.0f, endTimeS = 4.35f))
        fake1.engine.pushBuffer()
        fake1.engine.pushBuffer()
        fake1.engine.close() // terminates detectionFlow() → all inserts complete
        pipelineJob1.join()  // wait for all insertEvent() calls to finish

        // Verify phase 1 persisted 2 events
        val countAfterPhase1 = repository.getTotalDailyCount(today).first()
        assertThat(countAfterPhase1).isEqualTo(2)

        // --- Simulate OS kill + START_STICKY restart ---
        // PREF_MONITORING_WAS_ACTIVE is preserved (set before kill)
        prefs.edit().putBoolean(PREF_MONITORING_WAS_ACTIVE, true).commit()
        stateHolder.updateState(MonitoringState.Stopped) // momentary stop state on destroy
        stateHolder.updateState(MonitoringState.Active)  // new instance restarts → Active

        // --- Phase 2: Post-restart pipeline (new coordinator instance) ---
        val fake2 = buildFakePipelinePair()

        val pipelineJob2 = launch(start = CoroutineStart.UNDISPATCHED) {
            fake2.coordinator.detectionFlow().collect { event ->
                repository.insertEvent(
                    detectedAtEpochMs = System.currentTimeMillis(),
                    source = CoughSource.AUTO,
                    confidence = event.confidence,
                    eventType = event.type,
                ).getOrThrow() // surface any silent insert failure
            }
        }

        // Inject 1 more event through the restarted pipeline
        fake2.detector.scheduleEvent(buildDetectionEvent(EventType.COUGH))
        fake2.engine.pushBuffer()
        fake2.engine.close() // terminates detectionFlow() → insert completes
        pipelineJob2.join()  // wait for insertEvent() to finish

        // Verify phase 2 added 1 event (total = 3) — query events directly
        val allEventsAfterRestart = repository.observeEventsForDate(today).first()
        assertThat(allEventsAfterRestart).hasSize(3)

        // Final state must be Active (pipeline reconnected)
        assertThat(stateHolder.state.value).isInstanceOf(MonitoringState.Active::class.java)
    }

    // -----------------------------------------------------------------------
    // Test 4: Blocked state clears after simulated recovery
    // -----------------------------------------------------------------------

    /**
     * Simulates the microphone-recovery flow (reliability-policy.md §5):
     *  1. Service enters MICROPHONE_UNAVAILABLE blocked state.
     *  2. Recovery loop polls and finds the mic available.
     *  3. State transitions back to Active.
     *  4. Pipeline resumes — new events are persisted.
     *
     * Verification:
     *  - State transitions from Blocked(MICROPHONE_UNAVAILABLE) → Active.
     *  - After recovery, new detection events are persisted correctly.
     *  - PREF_MONITORING_WAS_ACTIVE is true after recovery.
     */
    @Test
    fun pipelineRecoveredAfterMicrophoneUnavailableBlocked() = runTest(UnconfinedTestDispatcher()) {
        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

        // Step 1: Enter MICROPHONE_UNAVAILABLE blocked state
        val blockedState = MonitoringState.Blocked(
            reason = BlockedReason.MICROPHONE_UNAVAILABLE,
            errorCode = "MICROPHONE_UNAVAILABLE",
            recoveryAction = RecoveryAction(
                label = "Close Other Audio Apps",
                deepLink = null,
            ),
        )
        stateHolder.updateState(blockedState)
        assertThat(stateHolder.state.value).isInstanceOf(MonitoringState.Blocked::class.java)

        // Step 2: Simulate mic becomes available → recovery loop succeeds
        // (In production: startMicrophoneRecoveryLoop detects isMicrophoneAvailable() = true)
        stateHolder.updateState(MonitoringState.Active)
        prefs.edit().putBoolean(PREF_MONITORING_WAS_ACTIVE, true).commit()

        // Step 3: Verify state is now Active
        assertThat(stateHolder.state.value).isInstanceOf(MonitoringState.Active::class.java)
        assertThat(prefs.getBoolean(PREF_MONITORING_WAS_ACTIVE, false)).isTrue()

        // Step 4: New pipeline resumes — events are persisted correctly
        val fake = buildFakePipelinePair()
        val pipelineJob = launch(start = CoroutineStart.UNDISPATCHED) {
            fake.coordinator.detectionFlow().collect { event ->
                repository.insertEvent(
                    detectedAtEpochMs = System.currentTimeMillis(),
                    source = CoughSource.AUTO,
                    confidence = event.confidence,
                    eventType = event.type,
                ).getOrThrow() // surface any silent insert failure
            }
        }

        fake.detector.scheduleEvent(buildDetectionEvent(EventType.COUGH))
        fake.engine.pushBuffer()
        fake.engine.close() // terminates detectionFlow() → insert completes
        pipelineJob.join()  // wait for insertEvent() to finish

        val count = repository.getTotalDailyCount(today).first()
        assertThat(count).isEqualTo(1)
    }

    // -----------------------------------------------------------------------
    // Test 5: No recovery event emitted when monitoring was not active
    // -----------------------------------------------------------------------

    /**
     * Verifies that [RecoveryEventEmitter] does NOT emit a [RecoveryEvent] when
     * PREF_MONITORING_WAS_ACTIVE is false — i.e., a clean stop was performed before the
     * OS-level restart. This guards against false-positive recovery events.
     */
    @Test
    fun noRecoveryEventEmittedWhenMonitoringWasNotActive() = testScope.runTest {
        prefs.edit()
            .putBoolean(PREF_MONITORING_WAS_ACTIVE, false)
            .putLong(PREF_LAST_RUNNING_TIME, System.currentTimeMillis() - 5_000L)
            .commit()

        val recoveredEvents = mutableListOf<RecoveryEvent>()
        val collectJob = launch {
            recoveryEmitter.recoveryFlow.take(1).toList(recoveredEvents)
        }

        // Replicate checkAndEmitRecovery logic — should not emit when wasActive=false
        val wasActive = prefs.getBoolean(PREF_MONITORING_WAS_ACTIVE, false)
        if (wasActive) {
            val nowMs = System.currentTimeMillis()
            val storedLastMs = prefs.getLong(PREF_LAST_RUNNING_TIME, nowMs)
            recoveryEmitter.tryEmit(
                RecoveryEvent(restartedAtMs = nowMs, estimatedGapMs = maxOf(0L, nowMs - storedLastMs))
            )
        }

        advanceUntilIdle()

        // No recovery event should have been emitted
        assertThat(recoveredEvents).isEmpty()

        collectJob.cancel()
    }

    // -----------------------------------------------------------------------
    // Test 6: Heartbeat preference freshness after pipeline restart
    // -----------------------------------------------------------------------

    /**
     * Verifies that after a pipeline restart, PREF_LAST_RUNNING_TIME is updated to a timestamp
     * close to "now" — ensuring the gap estimate in the next recovery event will be accurate.
     *
     * In production this is done inside [MonitoringForegroundService.startMonitoringPipeline]
     * immediately before the heartbeat loop and the pipeline collection job are started.
     */
    @Test
    fun lastRunningTimeIsRefreshedAfterPipelineRestart() = testScope.runTest {
        val stalePastMs = System.currentTimeMillis() - 120_000L // 2 minutes ago
        prefs.edit()
            .putBoolean(PREF_MONITORING_WAS_ACTIVE, true)
            .putLong(PREF_LAST_RUNNING_TIME, stalePastMs)
            .commit()

        // Simulate pipeline restart: PREF_LAST_RUNNING_TIME is refreshed
        val nowMs = System.currentTimeMillis()
        prefs.edit().putLong(PREF_LAST_RUNNING_TIME, nowMs).commit()

        val storedMs = prefs.getLong(PREF_LAST_RUNNING_TIME, 0L)
        assertThat(storedMs).isAtLeast(nowMs - 100L) // within 100 ms of the write
        assertThat(storedMs).isAtMost(nowMs + 100L)

        // The gap estimate after this restart would be minimal (< 1 s) — not a false gap
        val nextRestartAt = System.currentTimeMillis()
        val estimatedGap = maxOf(0L, nextRestartAt - storedMs)
        assertThat(estimatedGap).isLessThan(1_000L) // near-zero gap when heartbeat is fresh
    }

    // -----------------------------------------------------------------------
    // Private factory helpers
    // -----------------------------------------------------------------------

    /**
     * Convenience holder that wires a [FakeAudioCaptureEngine], [FakeCoughDetector], and
     * [DetectionCoordinator] together. Used in tests that need a fully functional fake pipeline
     * without extracting variables repeatedly.
     */
    private data class FakePipeline(
        val engine: FakeAudioCaptureEngine,
        val detector: FakeCoughDetector,
        val coordinator: DetectionCoordinator,
    )

    private fun buildFakePipelinePair(): FakePipeline {
        val engine = FakeAudioCaptureEngine()
        val detector = FakeCoughDetector()
        val coordinator = DetectionCoordinator(
            audioCaptureEngine = engine,
            featureExtractor = FeatureExtractor(),
            coughDetector = detector,
        )
        return FakePipeline(engine, detector, coordinator)
    }
}
