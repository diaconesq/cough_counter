package com.coughcounter.data

import com.coughcounter.data.db.CoughEventDao
import com.coughcounter.data.db.DailyCountDao
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.CoughSource
import com.coughcounter.data.model.EventLabel
import com.coughcounter.data.model.DailyCount
import com.coughcounter.data.repository.CoughCounterError
import com.coughcounter.data.repository.CoughRepositoryImpl
import com.coughcounter.data.repository.TransactionRunner
import com.coughcounter.domain.EventType
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for [CoughRepositoryImpl] verifying the core invariants from
 * docs/data/event-daily-contract.md, specifically:
 *
 * INV-1: daily_counts.count == COUNT(*) WHERE is_deleted=0 for that local_date
 * INV-3: is_deleted is monotonic (once true, never false again)
 * INV-4: daily_counts.count >= 0 always
 *
 * Uses in-memory fake DAOs and a no-op [TransactionRunner] so tests run on the JVM
 * without an Android environment.
 */
class CoughRepositoryTest {

    private lateinit var fakeEventDao: FakeCoughEventDao
    private lateinit var fakeDailyCountDao: FakeDailyCountDao
    private lateinit var repository: CoughRepositoryImpl

    // A known epoch ms: 2023-11-14 at 12:00 UTC – well away from midnight so that
    // ZoneId.systemDefault() adjustments don't shift the date regardless of timezone.
    private val baseEpochMs = 1_699_963_200_000L  // 2023-11-14T12:00:00Z

    @Before
    fun setUp() {
        fakeEventDao = FakeCoughEventDao()
        fakeDailyCountDao = FakeDailyCountDao(fakeEventDao)
        repository = CoughRepositoryImpl(
            coughEventDao = fakeEventDao,
            dailyCountDao = fakeDailyCountDao,
            transactionRunner = NoOpTransactionRunner(),
        )
    }

    // ── INSERT ───────────────────────────────────────────────────────────────

    @Test
    fun `insertEvent - INV-1 holds after single insert`() = runTest {
        val result = repository.insertEvent(baseEpochMs, CoughSource.AUTO)

        assertThat(result.isSuccess).isTrue()
        val event = result.getOrThrow()
        assertInv1(event.localDate)
        assertThat(dailyCountFor(event.localDate)).isEqualTo(1)
    }

    @Test
    fun `insertEvent - INV-1 holds after multiple inserts on the same day`() = runTest {
        repository.insertEvent(baseEpochMs, CoughSource.AUTO)
        repository.insertEvent(baseEpochMs + 1_000L, CoughSource.MANUAL)
        repository.insertEvent(baseEpochMs + 2_000L, CoughSource.AUTO)

        val localDate = fakeEventDao.events.first().localDate
        assertInv1(localDate)
        assertThat(dailyCountFor(localDate)).isEqualTo(3)
    }

    @Test
    fun `insertEvent - returns STORAGE_WRITE_FAILED on DAO failure`() = runTest {
        fakeEventDao.shouldThrowOnInsert = true

        val result = repository.insertEvent(baseEpochMs, CoughSource.AUTO)

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull())
            .isInstanceOf(CoughCounterError.StorageWriteFailed::class.java)
    }

    @Test
    fun `insertEvent - returns STORAGE_WRITE_FAILED for invalid epoch`() = runTest {
        val result = repository.insertEvent(detectedAtEpochMs = 0L, source = CoughSource.AUTO)

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull())
            .isInstanceOf(CoughCounterError.StorageWriteFailed::class.java)
    }

    // ── SOFT DELETE ──────────────────────────────────────────────────────────

    @Test
    fun `softDeleteEvent - INV-1 holds after delete, count decremented`() = runTest {
        val event1 = repository.insertEvent(baseEpochMs, CoughSource.AUTO).getOrThrow()
        repository.insertEvent(baseEpochMs + 1_000L, CoughSource.AUTO)

        repository.softDeleteEvent(event1.id)

        assertInv1(event1.localDate)
        assertThat(dailyCountFor(event1.localDate)).isEqualTo(1)
    }

    @Test
    fun `softDeleteEvent - count reaches 0 but daily_counts row is retained (INV-1 + continuity)`() = runTest {
        val event = repository.insertEvent(baseEpochMs, CoughSource.AUTO).getOrThrow()

        repository.softDeleteEvent(event.id)

        // Row must exist with count = 0 (not null, not absent) — keyed by (localDate, eventType)
        assertThat(fakeDailyCountDao.counts).containsKey(Pair(event.localDate, EventType.COUGH.name))
        assertThat(dailyCountFor(event.localDate)).isEqualTo(0)
        assertInv1(event.localDate)
    }

    @Test
    fun `softDeleteEvent - already-deleted event is no-op, returns success`() = runTest {
        val event = repository.insertEvent(baseEpochMs, CoughSource.AUTO).getOrThrow()
        repository.softDeleteEvent(event.id)
        val countAfterFirst = dailyCountFor(event.localDate)

        val result = repository.softDeleteEvent(event.id) // second call

        assertThat(result.isSuccess).isTrue()
        assertThat(dailyCountFor(event.localDate)).isEqualTo(countAfterFirst)
    }

    // ── INV-3: is_deleted is monotonic ───────────────────────────────────────

    @Test
    fun `INV-3 - soft-deleted event flag is never reset to false`() = runTest {
        val event = repository.insertEvent(baseEpochMs, CoughSource.AUTO).getOrThrow()
        repository.softDeleteEvent(event.id)

        val persisted = fakeEventDao.events.first { it.id == event.id }
        assertThat(persisted.isDeleted).isTrue()
    }

    // ── INV-4: count >= 0 always ─────────────────────────────────────────────

    @Test
    fun `INV-4 - daily count never goes negative after delete`() = runTest {
        val event = repository.insertEvent(baseEpochMs, CoughSource.AUTO).getOrThrow()
        repository.softDeleteEvent(event.id)

        assertThat(dailyCountFor(event.localDate)).isAtLeast(0)
    }

    // ── EDIT TIMESTAMP ───────────────────────────────────────────────────────

    @Test
    fun `editTimestamp same-day - INV-1 holds, count stays 1`() = runTest {
        val event = repository.insertEvent(baseEpochMs, CoughSource.AUTO).getOrThrow()

        val result = repository.editTimestamp(event.id, baseEpochMs + 5_000L, CoughSource.AUTO)

        assertThat(result.isSuccess).isTrue()
        assertInv1(event.localDate)
        assertThat(dailyCountFor(event.localDate)).isEqualTo(1)
    }

    @Test
    fun `editTimestamp cross-day - INV-1 holds for both dates`() = runTest {
        // 48 h offset guarantees a different calendar date in every timezone
        val laterEpochMs = baseEpochMs + 48L * 60 * 60 * 1_000
        val event = repository.insertEvent(baseEpochMs, CoughSource.AUTO).getOrThrow()

        val newEvent = repository.editTimestamp(event.id, laterEpochMs, CoughSource.AUTO)
            .getOrThrow()

        // Original date: all events deleted → count 0, row retained
        assertInv1(event.localDate)
        assertThat(dailyCountFor(event.localDate)).isEqualTo(0)
        assertThat(fakeDailyCountDao.counts).containsKey(Pair(event.localDate, EventType.COUGH.name))

        // New date: one active event
        assertInv1(newEvent.localDate)
        assertThat(dailyCountFor(newEvent.localDate)).isEqualTo(1)
    }

    @Test
    fun `editTimestamp - original event is soft-deleted (INV-5 preserved)`() = runTest {
        val event = repository.insertEvent(baseEpochMs, CoughSource.AUTO).getOrThrow()

        repository.editTimestamp(event.id, baseEpochMs + 5_000L, CoughSource.AUTO)

        val original = fakeEventDao.events.first { it.id == event.id }
        assertThat(original.isDeleted).isTrue()
        // detected_at_epoch_ms on the original row must be unchanged (INV-5)
        assertThat(original.detectedAtEpochMs).isEqualTo(baseEpochMs)
    }

    // ── EDIT NOTE ────────────────────────────────────────────────────────────

    @Test
    fun `editNote - does not change daily count or event count`() = runTest {
        val event = repository.insertEvent(baseEpochMs, CoughSource.AUTO).getOrThrow()
        val countBefore = dailyCountFor(event.localDate)

        repository.editNote(event.id, "updated note")

        assertThat(dailyCountFor(event.localDate)).isEqualTo(countBefore)
        val persisted = fakeEventDao.events.first { it.id == event.id }
        assertThat(persisted.note).isEqualTo("updated note")
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    /**
     * Asserts INV-1: the stored daily count for [localDate] equals the actual count of
     * non-deleted events in the fake event store for that date (per event type).
     */
    private fun assertInv1(localDate: String) {
        EventType.values().forEach { eventType ->
            val key = Pair(localDate, eventType.name)
            val storedCount = fakeDailyCountDao.counts[key]?.count ?: 0
            val actualCount = fakeEventDao.events.count {
                it.localDate == localDate && it.eventType == eventType && !it.isDeleted
            }
            assertWithMessage("INV-1: daily_counts.count for $localDate / $eventType")
                .that(storedCount)
                .isEqualTo(actualCount)
        }
    }

    private fun dailyCountFor(localDate: String): Int =
        EventType.values().sumOf { eventType ->
            fakeDailyCountDao.counts[Pair(localDate, eventType.name)]?.count ?: 0
        }
}

// ─────────────────────────────────────────────────────────────────────────────
// Test doubles
// ─────────────────────────────────────────────────────────────────────────────

/** In-memory fake that fully satisfies [CoughEventDao] without Room or SQLite. */
class FakeCoughEventDao : CoughEventDao {

    val events = mutableListOf<CoughEvent>()

    /** Set to true to simulate a DAO-level insert failure. */
    var shouldThrowOnInsert = false

    override suspend fun insert(event: CoughEvent) {
        if (shouldThrowOnInsert) error("Simulated insert failure")
        if (events.any { it.id == event.id }) error("UNIQUE constraint failed: cough_events.id")
        events.add(event)
    }

    override suspend fun softDelete(id: String, nowMs: Long): Int {
        val idx = events.indexOfFirst { it.id == id && !it.isDeleted }
        if (idx < 0) return 0
        events[idx] = events[idx].copy(isDeleted = true, updatedAtEpochMs = nowMs)
        return 1
    }

    override suspend fun getById(id: String): CoughEvent? =
        events.firstOrNull { it.id == id }

    override suspend fun countNonDeletedForDate(localDate: String, eventType: String): Int =
        events.count { it.localDate == localDate && it.eventType.name == eventType && !it.isDeleted }

    override suspend fun updateNote(id: String, note: String?, nowMs: Long): Int {
        val idx = events.indexOfFirst { it.id == id && !it.isDeleted }
        if (idx < 0) return 0
        events[idx] = events[idx].copy(note = note, updatedAtEpochMs = nowMs)
        return 1
    }

    override fun observeEventsForDate(localDate: String): Flow<List<CoughEvent>> =
        flowOf(events.filter { it.localDate == localDate && !it.isDeleted })

    override suspend fun updateLabel(id: String, label: EventLabel) {
        val idx = events.indexOfFirst { it.id == id }
        if (idx >= 0) events[idx] = events[idx].copy(label = label)
    }

    override suspend fun updateSnippetPath(id: String, path: String) {
        val idx = events.indexOfFirst { it.id == id }
        if (idx >= 0) events[idx] = events[idx].copy(snippetPath = path)
    }

    override suspend fun clearSnippetPath(path: String): Int {
        var updated = 0
        events.indices.forEach { idx ->
            if (events[idx].snippetPath == path) {
                events[idx] = events[idx].copy(snippetPath = null)
                updated++
            }
        }
        return updated
    }

    override suspend fun updateEventType(id: String, eventType: String, nowMs: Long): Int {
        val idx = events.indexOfFirst { it.id == id && !it.isDeleted }
        if (idx < 0) return 0
        events[idx] = events[idx].copy(
            eventType = EventType.valueOf(eventType),
            updatedAtEpochMs = nowMs,
        )
        return 1
    }

    override fun getEventsForExport(): Flow<List<CoughEvent>> =
        flowOf(events.filter { it.label != EventLabel.UNREVIEWED && !it.isDeleted })
}

/**
 * In-memory fake that satisfies [DailyCountDao].
 *
 * Uses a composite key map keyed on (localDate, eventType) to match the updated
 * [DailyCount] composite primary key schema.
 */
class FakeDailyCountDao(
    @Suppress("UNUSED_PARAMETER") eventDao: FakeCoughEventDao,
) : DailyCountDao {

    /** Key is (localDate, eventType.name). */
    val counts = mutableMapOf<Pair<String, String>, DailyCount>()

    override suspend fun upsertWithCount(dailyCount: DailyCount) {
        counts[Pair(dailyCount.localDate, dailyCount.eventType.name)] = dailyCount
    }

    override suspend fun getForDate(localDate: String, eventType: String): DailyCount? =
        counts[Pair(localDate, eventType)]

    override fun observeForDate(localDate: String, eventType: String): Flow<DailyCount?> =
        flowOf(counts[Pair(localDate, eventType)])

    override fun observeAll(): Flow<List<DailyCount>> =
        flowOf(counts.values.sortedByDescending { it.localDate })
}

/** [TransactionRunner] that executes its block immediately without starting a real transaction. */
class NoOpTransactionRunner : TransactionRunner {
    override suspend fun <T> invoke(block: suspend () -> T): T = block()
}
