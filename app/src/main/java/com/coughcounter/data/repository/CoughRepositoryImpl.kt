package com.coughcounter.data.repository

import androidx.room.withTransaction
import com.coughcounter.data.db.CoughCounterDatabase
import com.coughcounter.data.db.CoughEventDao
import com.coughcounter.data.db.DailyCountDao
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.CoughSource
import com.coughcounter.data.model.DailyCount
import com.coughcounter.data.model.EventLabel
import com.coughcounter.domain.EventType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

// ─────────────────────────────────────────────────────────────────────────────
// Transaction abstraction (for testability)
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Abstracts the creation of a database transaction scope.
 *
 * The production implementation delegates to [androidx.room.withTransaction]; test fakes execute
 * the block directly (no real transaction) so the repository can be unit-tested without an
 * Android environment.
 */
interface TransactionRunner {
    suspend operator fun <T> invoke(block: suspend () -> T): T
}

/**
 * Production [TransactionRunner] that wraps blocks in a Room `withTransaction` call,
 * ensuring all DAO operations in the block are committed or rolled back atomically.
 */
class DatabaseTransactionRunner @Inject constructor(
    private val db: CoughCounterDatabase,
) : TransactionRunner {
    override suspend fun <T> invoke(block: suspend () -> T): T = db.withTransaction(block)
}

// ─────────────────────────────────────────────────────────────────────────────
// Repository implementation
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Production implementation of [CoughRepository].
 *
 * Each mutating method:
 * 1. Runs entirely inside a [TransactionRunner] scope (atomic commit/rollback).
 * 2. Recomputes the affected [com.coughcounter.data.model.DailyCount] row(s) from the
 *    source-of-truth event table after every structural change, satisfying INV-1.
 * 3. Maps any exception to [CoughCounterError.StorageWriteFailed] via [safeDbOp] so that
 *    callers always receive a typed domain error rather than a raw exception.
 */
@Singleton
class CoughRepositoryImpl @Inject constructor(
    private val coughEventDao: CoughEventDao,
    private val dailyCountDao: DailyCountDao,
    private val transactionRunner: TransactionRunner,
) : CoughRepository {

    // ── Public API ───────────────────────────────────────────────────────────

    override suspend fun insertEvent(
        detectedAtEpochMs: Long,
        source: CoughSource,
        confidence: Float?,
        note: String?,
        eventType: EventType,
    ): Result<CoughEvent> = safeDbOp {
        require(detectedAtEpochMs > 0) { "detectedAtEpochMs must be > 0" }
        require(note == null || note.length <= 500) { "note must be ≤ 500 chars" }
        transactionRunner {
            val nowMs = currentTimeMs()
            val localDate = epochMsToLocalDate(detectedAtEpochMs)
            val event = CoughEvent(
                id = UUID.randomUUID().toString(),
                detectedAtEpochMs = detectedAtEpochMs,
                localDate = localDate,
                source = source,
                confidence = confidence,
                note = note,
                eventType = eventType,
                isDeleted = false,
                updatedAtEpochMs = nowMs,
            )
            coughEventDao.insert(event)
            val count = coughEventDao.countNonDeletedForDate(localDate, eventType.name)
            dailyCountDao.upsertWithCount(DailyCount(localDate, eventType, count, nowMs))
            event
        }
    }

    override suspend fun softDeleteEvent(eventId: String): Result<Unit> = safeDbOp {
        transactionRunner {
            val event = coughEventDao.getById(eventId)
            // Event not found or already deleted → no-op (per contract §4)
            if (event == null || event.isDeleted) return@transactionRunner

            val nowMs = currentTimeMs()
            coughEventDao.softDelete(eventId, nowMs)
            val count = coughEventDao.countNonDeletedForDate(event.localDate, event.eventType.name)
            check(count >= 0) { "Recount produced negative count for ${event.localDate}" }
            dailyCountDao.upsertWithCount(DailyCount(event.localDate, event.eventType, count, nowMs))
        }
    }

    override suspend fun editTimestamp(
        originalId: String,
        correctedEpochMs: Long,
        source: CoughSource,
        confidence: Float?,
        note: String?,
    ): Result<CoughEvent> = safeDbOp {
        require(correctedEpochMs > 0) { "correctedEpochMs must be > 0" }
        require(note == null || note.length <= 500) { "note must be ≤ 500 chars" }
        transactionRunner {
            val original = coughEventDao.getById(originalId)
                ?: error("Event $originalId not found")
            check(!original.isDeleted) { "Cannot edit a deleted event: $originalId" }

            val nowMs = currentTimeMs()
            val newLocalDate = epochMsToLocalDate(correctedEpochMs)
            val newEvent = CoughEvent(
                id = UUID.randomUUID().toString(),
                detectedAtEpochMs = correctedEpochMs,
                localDate = newLocalDate,
                source = source,
                confidence = confidence,
                note = note,
                eventType = original.eventType,  // inherit event type from original
                isDeleted = false,
                updatedAtEpochMs = nowMs,
            )

            // Step 1: soft-delete original (INV-5 – detected_at is immutable)
            coughEventDao.softDelete(originalId, nowMs)
            // Step 2: insert replacement
            coughEventDao.insert(newEvent)

            // Step 3a: recount original date for same event type
            val originalCount = coughEventDao.countNonDeletedForDate(
                original.localDate, original.eventType.name
            )
            check(originalCount >= 0) { "Recount produced negative count for ${original.localDate}" }
            dailyCountDao.upsertWithCount(
                DailyCount(original.localDate, original.eventType, originalCount, nowMs)
            )

            // Step 3b: recount new date (only if it differs from the original)
            if (newLocalDate != original.localDate) {
                val newCount = coughEventDao.countNonDeletedForDate(
                    newLocalDate, original.eventType.name
                )
                check(newCount >= 0) { "Recount produced negative count for $newLocalDate" }
                dailyCountDao.upsertWithCount(
                    DailyCount(newLocalDate, original.eventType, newCount, nowMs)
                )
            }

            newEvent
        }
    }

    override suspend fun editNote(eventId: String, newNote: String?): Result<Unit> = safeDbOp {
        require(newNote == null || newNote.length <= 500) { "note must be ≤ 500 chars" }
        transactionRunner {
            val nowMs = currentTimeMs()
            coughEventDao.updateNote(eventId, newNote, nowMs)
        }
        Unit
    }

    override fun observeEventsForDate(localDate: String): Flow<List<CoughEvent>> =
        coughEventDao.observeEventsForDate(localDate)

    override fun getDailyCount(date: String, eventType: EventType): Flow<DailyCount?> =
        dailyCountDao.observeForDate(date, eventType.name)

    override fun getTotalDailyCount(date: String): Flow<Int> {
        val flows = EventType.values().map { type ->
            dailyCountDao.observeForDate(date, type.name)
                .map { it?.count ?: 0 }
        }
        return combine(flows) { counts -> counts.sum() }
    }

    override fun observeAllDailyCounts(): Flow<List<DailyCount>> =
        dailyCountDao.observeAll()

    // ── Detection-review / export APIs (Wave 2) ──────────────────────────────

    override suspend fun updateEventLabel(eventId: String, label: EventLabel) {
        coughEventDao.updateLabel(eventId, label)
    }

    override suspend fun updateEventSnippetPath(eventId: String, path: String) {
        coughEventDao.updateSnippetPath(eventId, path)
    }

    override suspend fun clearSnippetPath(path: String) {
        coughEventDao.clearSnippetPath(path)
    }

    override fun getEventsForExport(): Flow<List<CoughEvent>> =
        coughEventDao.getEventsForExport()

    override suspend fun getEventById(eventId: String): CoughEvent? =
        coughEventDao.getById(eventId)

    override suspend fun updateEventType(eventId: String, newType: EventType): Result<Unit> = safeDbOp {
        transactionRunner {
            val event = coughEventDao.getById(eventId) ?: return@transactionRunner
            if (event.isDeleted || event.eventType == newType) return@transactionRunner

            val nowMs = currentTimeMs()
            coughEventDao.updateEventType(eventId, newType.name, nowMs)

            // Recount old type bucket
            val oldCount = coughEventDao.countNonDeletedForDate(event.localDate, event.eventType.name)
            dailyCountDao.upsertWithCount(DailyCount(event.localDate, event.eventType, oldCount, nowMs))

            // Recount new type bucket
            val newCount = coughEventDao.countNonDeletedForDate(event.localDate, newType.name)
            dailyCountDao.upsertWithCount(DailyCount(event.localDate, newType, newCount, nowMs))
        }
    }

    override suspend fun restoreEvent(eventId: String): Result<Unit> = safeDbOp {
        transactionRunner {
            val event = coughEventDao.getById(eventId) ?: return@transactionRunner
            if (!event.isDeleted) return@transactionRunner  // already active, no-op
            val nowMs = currentTimeMs()
            coughEventDao.restore(eventId, nowMs)
            val count = coughEventDao.countNonDeletedForDate(event.localDate, event.eventType.name)
            check(count >= 0) { "Recount produced negative count for ${event.localDate}" }
            dailyCountDao.upsertWithCount(DailyCount(event.localDate, event.eventType, count, nowMs))
        }
    }

    override suspend fun getSoftDeletedSnippetPaths(): List<String> =
        coughEventDao.getSoftDeletedSnippetPaths()

    // ── Helpers ──────────────────────────────────────────────────────────────

    private fun epochMsToLocalDate(epochMs: Long): String =
        Instant.ofEpochMilli(epochMs)
            .atZone(ZoneId.systemDefault())
            .toLocalDate()
            .toString() // YYYY-MM-DD

    /** Overridable in tests via subclassing; defaults to wall-clock time. */
    internal open fun currentTimeMs(): Long = System.currentTimeMillis()
}

// ─────────────────────────────────────────────────────────────────────────────
// Error-mapping helper
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Executes [block] inside `runCatching`; if any exception is thrown it is re-wrapped as
 * [CoughCounterError.StorageWriteFailed] so that callers always receive a typed domain error.
 */
private suspend fun <T> safeDbOp(block: suspend () -> T): Result<T> =
    runCatching { block() }
        .recoverCatching { cause -> throw CoughCounterError.StorageWriteFailed(cause.message) }
