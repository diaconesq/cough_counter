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
import com.coughcounter.domain.LatencyProbe
import com.coughcounter.monitoring.BlockedReason
import com.coughcounter.monitoring.LatencyProbeEmitter
import com.coughcounter.monitoring.MonitoringForegroundService.Companion.PREF_FILE
import com.coughcounter.monitoring.MonitoringForegroundService.Companion.PREF_LAST_RUNNING_TIME
import com.coughcounter.monitoring.MonitoringForegroundService.Companion.PREF_MONITORING_WAS_ACTIVE
import com.coughcounter.monitoring.MonitoringState
import com.coughcounter.monitoring.MonitoringStateHolder
import com.coughcounter.monitoring.RecoveryAction
import com.coughcounter.monitoring.RecoveryEvent
import com.coughcounter.monitoring.RecoveryEventEmitter
import com.coughcounter.notification.MonitoringNotificationManager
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
 * Integration tests verifying the full pipeline:
 * AudioCaptureEngine (faked) → DetectionCoordinator → CoughRepository → DailyCount
 *
 * Uses manual dependency construction with:
 *  - [FakeAudioCaptureEngine] — emits synthetic PCM buffers on demand
 *  - [FakeCoughDetector]      — emits [DetectionEvent]s on command
 *  - In-memory Room database  — isolated per test, zero disk I/O
 *  - Real [CoughRepositoryImpl] — exercises the full transaction/count logic
 *
 * No Hilt DI: dependencies are wired manually so this test class is independent of
 * [com.coughcounter.ui.TestDataModule] (which provides a fake repository for UI tests).
 */
@ExperimentalCoroutinesApi
@RunWith(AndroidJUnit4::class)
class MonitoringIntegrationTest {

    // -----------------------------------------------------------------------
    // Infrastructure
    // -----------------------------------------------------------------------

    private lateinit var db: CoughCounterDatabase
    private lateinit var repository: CoughRepositoryImpl
    private lateinit var fakeAudioEngine: FakeAudioCaptureEngine
    private lateinit var fakeCoughDetector: FakeCoughDetector
    private lateinit var coordinator: DetectionCoordinator
    private lateinit var latencyProbeEmitter: LatencyProbeEmitter
    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, CoughCounterDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val transactionRunner = DatabaseTransactionRunner(db)
        repository = CoughRepositoryImpl(
            coughEventDao = db.coughEventDao(),
            dailyCountDao = db.dailyCountDao(),
            transactionRunner = transactionRunner,
        )
        fakeAudioEngine = FakeAudioCaptureEngine()
        fakeCoughDetector = FakeCoughDetector()
        coordinator = DetectionCoordinator(
            audioCaptureEngine = fakeAudioEngine,
            featureExtractor = FeatureExtractor(),
            coughDetector = fakeCoughDetector,
        )
        latencyProbeEmitter = LatencyProbeEmitter()
    }

    @After
    fun teardown() {
        fakeAudioEngine.close()
        db.close()
    }

    // -----------------------------------------------------------------------
    // Test 1: Pipeline persists detection
    // -----------------------------------------------------------------------

    /**
     * Inject one synthetic COUGH DetectionEvent into the coordinator.
     * Verify that [CoughRepositoryImpl] stores a matching [CoughEvent].
     *
     * Uses [UnconfinedTestDispatcher] so the pipeline coroutine starts eagerly:
     * detectionFlow() calls coughDetector.reset() immediately on launch, then suspends
     * waiting for audio. We schedule the event *after* reset() runs so it isn't cleared.
     */
    @Test
    fun pipelinePersistsDetection() = runTest(UnconfinedTestDispatcher()) {
        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val syntheticEvent = buildDetectionEvent(EventType.COUGH)

        // Wire coordinator → repository. With CoroutineStart.UNDISPATCHED, launch{} always
        // starts the pipeline body synchronously on the calling thread until the first
        // real suspension (channel.receive()), regardless of dispatcher or thread context.
        // This guarantees detectionFlow() calls reset() before control returns here.
        val pipelineJob = launch(start = CoroutineStart.UNDISPATCHED) {
            coordinator.detectionFlow().collect { event ->
                repository.insertEvent(
                    detectedAtEpochMs = System.currentTimeMillis(),
                    source = CoughSource.AUTO,
                    confidence = event.confidence,
                    eventType = event.type,
                ).getOrThrow() // surface any insert failure immediately
            }
        }

        // Schedule event AFTER reset() has run (otherwise reset() clears it)
        fakeCoughDetector.scheduleEvent(syntheticEvent)
        fakeAudioEngine.pushBuffer()   // pipeline resumes inline: event detected → insertEvent() → IO
        fakeAudioEngine.close()        // terminates detectionFlow() after insert completes
        pipelineJob.join()             // wait until IO transaction committed and pipeline finishes

        // Verify persisted event
        val events = repository.observeEventsForDate(today).first()
        assertThat(events).hasSize(1)
        assertThat(events[0].eventType).isEqualTo(EventType.COUGH)
        assertThat(events[0].source).isEqualTo(CoughSource.AUTO)
        assertThat(events[0].isDeleted).isFalse()
    }

    // -----------------------------------------------------------------------
    // Test 2: DailyCount increments for COUGH and THROAT_CLEAR
    // -----------------------------------------------------------------------

    /**
     * Inject 3 COUGH + 2 THROAT_CLEAR events. Verify daily counts are correct.
     */
    @Test
    fun dailyCountIncrementsPerType() = testScope.runTest {
        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

        // Insert events directly via the repository (simulating processed pipeline output)
        repeat(3) {
            repository.insertEvent(
                detectedAtEpochMs = System.currentTimeMillis(),
                source = CoughSource.AUTO,
                confidence = 0.75f,
                eventType = EventType.COUGH,
            )
        }
        repeat(2) {
            repository.insertEvent(
                detectedAtEpochMs = System.currentTimeMillis(),
                source = CoughSource.AUTO,
                confidence = 0.65f,
                eventType = EventType.THROAT_CLEAR,
            )
        }

        advanceUntilIdle()

        val total = repository.getTotalDailyCount(today).first()
        assertThat(total).isEqualTo(5)

        val coughCount = repository.getDailyCount(today, EventType.COUGH).first()
        assertThat(coughCount?.count).isEqualTo(3)

        val throatClearCount = repository.getDailyCount(today, EventType.THROAT_CLEAR).first()
        assertThat(throatClearCount?.count).isEqualTo(2)
    }

    // -----------------------------------------------------------------------
    // Test 3: replacesId deduplication — merge supersedes original event
    // -----------------------------------------------------------------------

    /**
     * Simulate the DetectionCoordinator's merge scenario:
     *  - Event A is inserted (original detection)
     *  - Event B with replacesId=A.id is processed → service soft-deletes A and inserts B
     *
     * After processing: only 1 active event remains (B's data).
     */
    @Test
    fun replacesIdDeduplication() = testScope.runTest {
        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

        // Insert event A
        val insertResultA = repository.insertEvent(
            detectedAtEpochMs = System.currentTimeMillis(),
            source = CoughSource.AUTO,
            confidence = 0.70f,
            eventType = EventType.COUGH,
        )
        val coughEventA = insertResultA.getOrThrow()
        val detectionIdA = "det-id-A"
        val detectionIdToRepoId = mutableMapOf(detectionIdA to coughEventA.id)

        advanceUntilIdle()

        // Event B replaces A (merge scenario)
        val eventB = buildDetectionEvent(EventType.COUGH, confidence = 0.80f, replacesId = detectionIdA)

        // Simulate what MonitoringForegroundService does on replacesId
        val originalRepoId = detectionIdToRepoId[eventB.replacesId]
        if (originalRepoId != null) {
            repository.softDeleteEvent(originalRepoId)
        }
        val insertResultB = repository.insertEvent(
            detectedAtEpochMs = System.currentTimeMillis(),
            source = CoughSource.AUTO,
            confidence = eventB.confidence,
            eventType = eventB.type,
        )
        assertThat(insertResultB.isSuccess).isTrue()

        advanceUntilIdle()

        // Verify: only 1 active (non-deleted) event remains
        val activeEvents = repository.observeEventsForDate(today).first()
        assertThat(activeEvents).hasSize(1)

        // Verify the daily count is 1 (soft-delete decremented, insert incremented)
        val coughCount = repository.getDailyCount(today, EventType.COUGH).first()
        assertThat(coughCount?.count).isEqualTo(1)
    }

    // -----------------------------------------------------------------------
    // Test 4: Latency SLA — detectToPersistedMs < 2 000 ms
    // -----------------------------------------------------------------------

    /**
     * Insert an event and measure the latency between detection and persistence.
     * Asserts [LatencyProbe.detectToPersistedMs] < 2 000 ms (event-daily-contract.md §5).
     */
    @Test
    fun latencySlaUnder2000ms() = testScope.runTest {
        val probes = mutableListOf<LatencyProbe>()
        val collectJob = launch {
            latencyProbeEmitter.probeFlow.take(1).toList(probes)
        }

        val detectedAtMs = System.currentTimeMillis()
        val result = repository.insertEvent(
            detectedAtEpochMs = detectedAtMs,
            source = CoughSource.AUTO,
            confidence = 0.75f,
            eventType = EventType.COUGH,
        )
        result.getOrThrow().also { event ->
            val persistedAtMs = event.updatedAtEpochMs
            latencyProbeEmitter.tryEmit(
                LatencyProbe(
                    eventId = "test-event-id",
                    detectedAtEpochMs = detectedAtMs,
                    persistedAtEpochMs = persistedAtMs,
                    dailyCountUpdatedAtEpochMs = persistedAtMs,
                )
            )
        }

        advanceUntilIdle()

        assertThat(probes).hasSize(1)
        assertThat(probes[0].detectToPersistedMs).isLessThan(2_000L)
        assertThat(probes[0].detectToDailyMs).isLessThan(2_000L)
    }

    // -----------------------------------------------------------------------
    // Test 5: Recovery on restart — RecoveryEvent emitted with non-zero gap
    // -----------------------------------------------------------------------

    /**
     * Simulate a START_STICKY restart scenario:
     *  1. Set [PREF_MONITORING_WAS_ACTIVE] = true (monitoring was active)
     *  2. Set [PREF_LAST_RUNNING_TIME] to 5 seconds ago (simulating a 5 s gap)
     *  3. Invoke [RecoveryEventEmitter] via the same logic used by the service
     *  4. Verify a [RecoveryEvent] is emitted with estimatedGapMs > 0
     *
     * This test uses [RecoveryEventEmitter] directly to verify the recovery contract without
     * starting a real Android Service.
     */
    @Test
    fun recoveryEmittedOnRestart() = testScope.runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs: SharedPreferences =
            context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)

        val gapMs = 5_000L
        val lastRunningMs = System.currentTimeMillis() - gapMs

        prefs.edit()
            .putBoolean(PREF_MONITORING_WAS_ACTIVE, true)
            .putLong(PREF_LAST_RUNNING_TIME, lastRunningMs)
            .commit()   // commit() is synchronous; required in tests

        val recoveryEmitter = RecoveryEventEmitter()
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

        // Cleanup
        collectJob.cancel()
        prefs.edit().clear().commit()
    }

    // -----------------------------------------------------------------------
    // Test 6: AUTO_RESUME_BLOCKED state emitted with remediation guidance
    // -----------------------------------------------------------------------

    /**
     * Verify that when automatic resume cannot be completed (e.g., OEM battery restriction
     * blocks the service on boot), the monitoring state transitions to
     * [MonitoringState.Blocked] with [BlockedReason.AUTO_RESUME_BLOCKED] and surfaces
     * remediation guidance via [RecoveryAction].
     *
     * This test replicates the logic in [MonitoringForegroundService.handleAutoResumeBlocked] and
     * [MonitoringForegroundService.enterBlockedState] using [MonitoringStateHolder] directly,
     * without requiring a live Android Service.
     *
     * Verification: AUTO_RESUME_BLOCKED errorCode matches, and recoveryAction.label is non-empty.
     */
    @Test
    fun autoResumeBlockedStateEmittedWithRemediationGuidance() = testScope.runTest {
        val stateHolder = MonitoringStateHolder()

        // Simulate MonitoringForegroundService.handleAutoResumeBlocked() → enterBlockedState()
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
        assertThat(observedState).isInstanceOf(MonitoringState.Blocked::class.java)
        val blockedState = observedState as MonitoringState.Blocked
        assertThat(blockedState.reason).isEqualTo(BlockedReason.AUTO_RESUME_BLOCKED)
        assertThat(blockedState.errorCode).isEqualTo("AUTO_RESUME_BLOCKED")
        // Remediation guidance must be present (non-empty label) — blocked-state UX contract
        assertThat(blockedState.recoveryAction.label).isNotEmpty()

        // Verify the notification renders the action button (FIX-4: deepLink=null must not
        // suppress the button for AUTO_RESUME_BLOCKED).
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notificationManager = MonitoringNotificationManager(context)
        val notification = notificationManager.buildNotification(blockedState)
        assertThat(notification.actions).isNotNull()
        assertThat(notification.actions).isNotEmpty()
        assertThat(notification.actions[0].actionIntent).isNotNull()
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private fun buildDetectionEvent(
        type: EventType,
        confidence: Float = 0.75f,
        replacesId: String? = null,
    ): DetectionEvent = DetectionEvent(
        onsetTimeS = 1.0f,
        peakTimeS = 1.15f,
        endTimeS = 1.35f,
        durationMs = 350f,
        onsetRiseMs = 80f,
        peakSnrDb = 12.0f,
        peakFlux = 0.45f,
        peakBer = 0.30f,
        confidence = confidence,
        zone = DetectionZone.ACCEPT,
        type = type,
        noiseFloorDb = -42.0f,
        merged = replacesId != null,
        replacesId = replacesId,
    )
}
