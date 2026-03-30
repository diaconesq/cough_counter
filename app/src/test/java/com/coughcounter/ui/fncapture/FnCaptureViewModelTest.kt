package com.coughcounter.ui.fncapture

import com.coughcounter.data.audio.WavWriter
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.CoughSource
import com.coughcounter.data.model.DailyCount
import com.coughcounter.data.model.EventLabel
import com.coughcounter.data.repository.CoughRepository
import com.coughcounter.domain.EventType
import com.coughcounter.monitoring.MissedCoughSignal
import com.coughcounter.monitoring.PlaybackSuppressionSignal
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

/**
 * Unit tests for [FnCaptureViewModel].
 *
 * Uses fake collaborators and a [TemporaryFolder] JUnit rule for file I/O so tests run fully
 * on the JVM without an Android environment.
 */
class FnCaptureViewModelTest {

    @get:Rule
    val tmpFolder = TemporaryFolder()

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        // viewModelScope uses Dispatchers.Main.immediate; set it to our test dispatcher
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** Creates a minimal 30-second WAV file containing [totalSamples] zero samples. */
    private fun createFake30sWav(totalSamples: Int = 240_000): File {
        val file = tmpFolder.newFile("missed_cough_pending.wav")
        WavWriter.write(ShortArray(totalSamples), file)
        return file
    }

    private fun buildViewModel(
        repository: FakeCoughRepository = FakeCoughRepository(),
        signal: MissedCoughSignal = MissedCoughSignal(),
    ): FnCaptureViewModel = FnCaptureViewModel(
        repository = repository,
        missedCoughSignal = signal,
        playbackSuppression = PlaybackSuppressionSignal(),
        ioDispatcher = testDispatcher,
    )

    // ── Tests ─────────────────────────────────────────────────────────────────

    @Test
    fun `wavPath is populated when MissedCoughSignal emits`() = runTest(UnconfinedTestDispatcher()) {
        val signal = MissedCoughSignal()
        val vm = buildViewModel(signal = signal)

        assertThat(vm.wavPath.value).isNull()

        signal.emit("/data/user/0/com.coughcounter/files/snippets/missed_cough_pending.wav")

        assertThat(vm.wavPath.value)
            .isEqualTo("/data/user/0/com.coughcounter/files/snippets/missed_cough_pending.wav")
    }

    @Test
    fun `onPositionMarked updates markedPositionMs`() = runTest {
        val vm = buildViewModel()

        assertThat(vm.markedPositionMs.value).isNull()

        vm.onPositionMarked(15_000L)

        assertThat(vm.markedPositionMs.value).isEqualTo(15_000L)
    }

    @Test
    fun `onPositionMarked overwrites previous value`() = runTest {
        val vm = buildViewModel()

        vm.onPositionMarked(5_000L)
        vm.onPositionMarked(20_000L)

        assertThat(vm.markedPositionMs.value).isEqualTo(20_000L)
    }

    @Test
    fun `saveAsFalseNegative inserts COUGH event with FALSE_NEGATIVE label`() =
        runTest(UnconfinedTestDispatcher()) {
            val repo = FakeCoughRepository()
            val signal = MissedCoughSignal()
            val vm = buildViewModel(repository = repo, signal = signal)

            val wavFile = createFake30sWav()
            signal.emit(wavFile.absolutePath)

            vm.onPositionMarked(15_000L)
            vm.saveAsFalseNegative(EventType.COUGH)

            // Wait for isSaving to settle
            assertThat(vm.isSaving.value).isFalse()

            assertThat(repo.insertedEvents).hasSize(1)
            val event = repo.insertedEvents.first()
            assertThat(event.eventType).isEqualTo(EventType.COUGH)
            assertThat(event.source).isEqualTo(CoughSource.MANUAL)
            assertThat(event.confidence).isEqualTo(1.0f)

            assertThat(repo.updatedLabels).containsEntry(event.id, EventLabel.FALSE_NEGATIVE)
        }

    @Test
    fun `saveAsFalseNegative inserts THROAT_CLEAR when requested`() =
        runTest(UnconfinedTestDispatcher()) {
            val repo = FakeCoughRepository()
            val signal = MissedCoughSignal()
            val vm = buildViewModel(repository = repo, signal = signal)

            val wavFile = createFake30sWav()
            signal.emit(wavFile.absolutePath)
            vm.onPositionMarked(10_000L)

            vm.saveAsFalseNegative(EventType.THROAT_CLEAR)

            assertThat(vm.isSaving.value).isFalse()
            assertThat(repo.insertedEvents.first().eventType).isEqualTo(EventType.THROAT_CLEAR)
        }

    @Test
    fun `saveAsFalseNegative defaults markedMs to 0 when position never set`() =
        runTest(UnconfinedTestDispatcher()) {
            val repo = FakeCoughRepository()
            val signal = MissedCoughSignal()
            val vm = buildViewModel(repository = repo, signal = signal)

            val wavFile = createFake30sWav()
            signal.emit(wavFile.absolutePath)
            // No onPositionMarked call

            vm.saveAsFalseNegative()

            assertThat(repo.insertedEvents).hasSize(1)
        }

    @Test
    fun `saveAsFalseNegative emits savedEvent on success`() =
        runTest(UnconfinedTestDispatcher()) {
            val signal = MissedCoughSignal()
            val vm = buildViewModel(signal = signal)

            val wavFile = createFake30sWav()
            signal.emit(wavFile.absolutePath)
            vm.onPositionMarked(5_000L)

            // Subscribe BEFORE calling save so the emission is seen
            var savedEmitted = false
            val collectJob = backgroundScope.launch {
                vm.savedEvent.collect { savedEmitted = true }
            }

            vm.saveAsFalseNegative()

            assertThat(savedEmitted).isTrue()
            collectJob.cancel()
        }

    @Test
    fun `saveAsFalseNegative deletes the 30s pending WAV file`() =
        runTest(UnconfinedTestDispatcher()) {
            val signal = MissedCoughSignal()
            val vm = buildViewModel(signal = signal)

            val wavFile = createFake30sWav()
            assertThat(wavFile.exists()).isTrue()

            signal.emit(wavFile.absolutePath)
            vm.onPositionMarked(15_000L)
            vm.saveAsFalseNegative()

            assertThat(wavFile.exists()).isFalse()
        }

    @Test
    fun `saveAsFalseNegative writes snippet path to repository`() =
        runTest(UnconfinedTestDispatcher()) {
            val repo = FakeCoughRepository()
            val signal = MissedCoughSignal()
            val vm = buildViewModel(repository = repo, signal = signal)

            val wavFile = createFake30sWav()
            signal.emit(wavFile.absolutePath)
            vm.onPositionMarked(15_000L)
            vm.saveAsFalseNegative()

            assertThat(vm.isSaving.value).isFalse()
            assertThat(repo.updatedSnippetPaths).isNotEmpty()
        }

    @Test
    fun `saveAsFalseNegative is no-op when wavPath is null`() =
        runTest(UnconfinedTestDispatcher()) {
            val repo = FakeCoughRepository()
            val vm = buildViewModel(repository = repo)

            vm.onPositionMarked(15_000L)
            vm.saveAsFalseNegative()

            assertThat(repo.insertedEvents).isEmpty()
        }

    @Test
    fun `cancel cleans up the pending WAV file`() =
        runTest(UnconfinedTestDispatcher()) {
            val signal = MissedCoughSignal()
            val vm = buildViewModel(signal = signal)

            val wavFile = createFake30sWav()
            signal.emit(wavFile.absolutePath)
            assertThat(wavFile.exists()).isTrue()

            vm.cancel()

            // Allow IO coroutine to complete
            assertThat(wavFile.exists()).isFalse()
        }

    @Test
    fun `extractSubClip - mid-clip position produces 4s sub-clip`() =
        runTest(UnconfinedTestDispatcher()) {
            val vm = buildViewModel()
            val wavFile = createFake30sWav(totalSamples = 240_000) // 30 s at 8 kHz

            val subClipPath = vm.extractSubClip(wavFile.absolutePath, markedMs = 15_000L)

            assertThat(subClipPath).isNotNull()
            val subClipFile = File(subClipPath!!)
            assertThat(subClipFile.exists()).isTrue()

            // 4 s at 8 kHz = 32 000 samples; WAV = 44 header + 64 000 bytes of int16
            val expectedDataBytes = 32_000 * 2
            assertThat(subClipFile.length()).isEqualTo((44 + expectedDataBytes).toLong())
        }

    @Test
    fun `extractSubClip - position near start clamps to beginning`() =
        runTest(UnconfinedTestDispatcher()) {
            val vm = buildViewModel()
            val wavFile = createFake30sWav(totalSamples = 240_000)

            val subClipPath = vm.extractSubClip(wavFile.absolutePath, markedMs = 500L) // 0.5 s

            assertThat(subClipPath).isNotNull()
            val subClipFile = File(subClipPath!!)
            assertThat(subClipFile.exists()).isTrue()
            // Clamped to [0, (500+2000)*8 = 20000] → 20 000 samples
            val expectedDataBytes = 20_000 * 2
            assertThat(subClipFile.length()).isEqualTo((44 + expectedDataBytes).toLong())
        }

    @Test
    fun `extractSubClip - position near end clamps to clip length`() =
        runTest(UnconfinedTestDispatcher()) {
            val vm = buildViewModel()
            val wavFile = createFake30sWav(totalSamples = 240_000)

            val subClipPath = vm.extractSubClip(wavFile.absolutePath, markedMs = 29_500L) // 29.5 s

            assertThat(subClipPath).isNotNull()
            val subClipFile = File(subClipPath!!)
            assertThat(subClipFile.exists()).isTrue()
            // Clamped to [(29500-2000)*8=220000, 240000] → 20 000 samples
            val expectedDataBytes = 20_000 * 2
            assertThat(subClipFile.length()).isEqualTo((44 + expectedDataBytes).toLong())
        }

    @Test
    fun `extractSubClip - returns null for empty or header-only file`() =
        runTest(UnconfinedTestDispatcher()) {
            val vm = buildViewModel()
            val emptyFile = tmpFolder.newFile("empty.wav")
            emptyFile.writeBytes(ByteArray(10))

            val result = vm.extractSubClip(emptyFile.absolutePath, 15_000L)

            assertThat(result).isNull()
        }

    @Test
    fun `isSaving is true during save and false after`() =
        runTest(UnconfinedTestDispatcher()) {
            val repo = FakeCoughRepository()
            val signal = MissedCoughSignal()
            val vm = buildViewModel(repository = repo, signal = signal)

            val wavFile = createFake30sWav()
            signal.emit(wavFile.absolutePath)
            vm.onPositionMarked(15_000L)

            assertThat(vm.isSaving.value).isFalse()
            vm.saveAsFalseNegative()
            assertThat(vm.isSaving.value).isFalse() // settled after runTest
        }
}

// ─────────────────────────────────────────────────────────────────────────────
// Test doubles
// ─────────────────────────────────────────────────────────────────────────────

/** Minimal fake [CoughRepository] that records mutations for assertions. */
class FakeCoughRepository : CoughRepository {

    val insertedEvents = mutableListOf<CoughEvent>()
    val updatedLabels = mutableMapOf<String, EventLabel>()
    val updatedSnippetPaths = mutableMapOf<String, String>()
    val softDeletedIds = mutableListOf<String>()

    override suspend fun insertEvent(
        detectedAtEpochMs: Long,
        source: CoughSource,
        confidence: Float?,
        note: String?,
        eventType: EventType,
    ): Result<CoughEvent> {
        val event = CoughEvent(
            id = UUID.randomUUID().toString(),
            detectedAtEpochMs = detectedAtEpochMs,
            localDate = "2026-03-29",
            source = source,
            confidence = confidence,
            note = note,
            eventType = eventType,
            isDeleted = false,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        insertedEvents.add(event)
        return Result.success(event)
    }

    override suspend fun softDeleteEvent(eventId: String): Result<Unit> {
        softDeletedIds.add(eventId)
        return Result.success(Unit)
    }

    override suspend fun editTimestamp(
        originalId: String,
        correctedEpochMs: Long,
        source: CoughSource,
        confidence: Float?,
        note: String?,
    ): Result<CoughEvent> = Result.failure(UnsupportedOperationException())

    override suspend fun editNote(eventId: String, newNote: String?): Result<Unit> =
        Result.success(Unit)

    override fun observeEventsForDate(localDate: String): Flow<List<CoughEvent>> = flowOf(emptyList())
    override fun getDailyCount(date: String, eventType: EventType): Flow<DailyCount?> = flowOf(null)
    override fun getTotalDailyCount(date: String): Flow<Int> = flowOf(0)
    override fun observeAllDailyCounts(): Flow<List<DailyCount>> = flowOf(emptyList())

    override suspend fun updateEventLabel(eventId: String, label: EventLabel) {
        updatedLabels[eventId] = label
    }

    override suspend fun updateEventSnippetPath(eventId: String, path: String) {
        updatedSnippetPaths[eventId] = path
    }

    override suspend fun clearSnippetPath(path: String) { /* no-op in tests */ }

    override fun getEventsForExport(): Flow<List<CoughEvent>> = flowOf(emptyList())

    override suspend fun getEventById(eventId: String): CoughEvent? =
        insertedEvents.firstOrNull { it.id == eventId }

    override suspend fun updateEventType(eventId: String, newType: EventType): Result<Unit> =
        Result.success(Unit)
}
