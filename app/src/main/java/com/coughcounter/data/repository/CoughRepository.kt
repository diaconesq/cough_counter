package com.coughcounter.data.repository

import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.CoughSource
import com.coughcounter.data.model.DailyCount
import com.coughcounter.data.model.EventLabel
import com.coughcounter.domain.EventType
import kotlinx.coroutines.flow.Flow

// ─────────────────────────────────────────────────────────────────────────────
// Error domain
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Sealed hierarchy of domain-level errors emitted by [CoughRepository].
 *
 * Extends [Exception] so that results can be propagated via [kotlin.Result] / `runCatching`
 * without an additional wrapper type.
 */
sealed class CoughCounterError(message: String?) : Exception(message) {

    /**
     * Emitted whenever a database write fails for any reason: constraint violation, IO error,
     * negative-count integrity check, or any other exception thrown inside a mutation
     * transaction.
     *
     * **Guarantee:** by the time this error is emitted the underlying transaction has been rolled
     * back, so no partial aggregate drift will have been committed to storage.
     */
    data class StorageWriteFailed(override val message: String?) : CoughCounterError(message)
}

// ─────────────────────────────────────────────────────────────────────────────
// Repository interface
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Single source of truth for cough event persistence and daily aggregate maintenance.
 *
 * Every mutating operation is executed inside a single database transaction (see
 * docs/data/event-daily-contract.md §3). The daily aggregate (daily_counts table) is always
 * kept consistent with the event table per INV-1 at every commit boundary.
 *
 * Errors are surfaced as [kotlin.Result.failure] wrapping [CoughCounterError.StorageWriteFailed];
 * the operation is guaranteed to have been fully rolled back before the failure is returned.
 */
interface CoughRepository {

    /**
     * Inserts a new cough event and atomically updates the daily aggregate for its [local_date]
     * and [eventType].
     *
     * - Generates a UUID v4 for the new row.
     * - Derives `local_date` from [detectedAtEpochMs] using the device's default timezone.
     * - Sets `updated_at_epoch_ms` to wall-clock time at write.
     *
     * @param eventType  The type of event; defaults to [EventType.COUGH].
     * @return The persisted [CoughEvent] on success, or failure with [CoughCounterError.StorageWriteFailed].
     */
    suspend fun insertEvent(
        detectedAtEpochMs: Long,
        source: CoughSource,
        confidence: Float? = null,
        note: String? = null,
        eventType: EventType = EventType.COUGH,
    ): Result<CoughEvent>

    /**
     * Soft-deletes the event identified by [eventId] and recounts the affected daily aggregate.
     *
     * If the event is already soft-deleted this is a no-op that returns [Result.success].
     * The `daily_counts` row for the affected date is retained even when its count reaches 0
     * (INV-1 + UI history continuity).
     *
     * @return [Result.success] on completion, or failure with [CoughCounterError.StorageWriteFailed].
     */
    suspend fun softDeleteEvent(eventId: String): Result<Unit>

    /**
     * Corrects the timestamp of an existing event.
     *
     * Because `detected_at_epoch_ms` is immutable (INV-5), this is modelled as a soft-delete of
     * the original row followed by an insert of a new row with [correctedEpochMs]. Both the
     * original and new `local_date` values are recounted within the same transaction, correctly
     * handling cross-day edits.
     *
     * @return The newly inserted [CoughEvent] on success, or failure with [CoughCounterError.StorageWriteFailed].
     */
    suspend fun editTimestamp(
        originalId: String,
        correctedEpochMs: Long,
        source: CoughSource,
        confidence: Float? = null,
        note: String? = null,
    ): Result<CoughEvent>

    /**
     * Updates the free-text annotation on a non-deleted event.
     *
     * This mutation does not affect daily_counts because the event count is unchanged.
     *
     * @return [Result.success] on completion, or failure with [CoughCounterError.StorageWriteFailed].
     */
    suspend fun editNote(eventId: String, newNote: String?): Result<Unit>

    /**
     * Live stream of all non-deleted events for [localDate], ordered by detection time ascending.
     * Emits a new list whenever the underlying data changes.
     */
    fun observeEventsForDate(localDate: String): Flow<List<CoughEvent>>

    /**
     * Live stream of the daily aggregate for [date] and [eventType].
     * Emits null when no events of that type have ever been recorded on that date.
     */
    fun getDailyCount(date: String, eventType: EventType): Flow<DailyCount?>

    /**
     * Live stream of the total daily event count (all event types combined) for [date].
     * Emits 0 when no events have ever been recorded on that date.
     */
    fun getTotalDailyCount(date: String): Flow<Int>

    /** Live stream of all daily aggregates, newest date first. */
    fun observeAllDailyCounts(): Flow<List<DailyCount>>

    // ── Detection-review / export APIs (Wave 2) ───────────────────────────────

    /**
     * Records a triage [label] decision for the event identified by [eventId].
     * Count-neutral: does not affect daily_counts.
     */
    suspend fun updateEventLabel(eventId: String, label: EventLabel)

    /**
     * Persists the app-private storage [path] of the WAV clip for the event identified by [eventId].
     */
    suspend fun updateEventSnippetPath(eventId: String, path: String)

    /**
     * Clears the `snippet_path` column for any event whose stored path matches [path].
     * Called by the snippet retention policy after a clip file has been deleted from disk.
     */
    suspend fun clearSnippetPath(path: String)

    /**
     * Live Flow of all non-deleted events that have a triage decision (not UNREVIEWED),
     * ordered by detection timestamp ascending. Drives the ML-training export pipeline.
     */
    fun getEventsForExport(): Flow<List<CoughEvent>>

    /**
     * Returns the [CoughEvent] with the given [eventId], or null if not found.
     * Includes soft-deleted rows.
     */
    suspend fun getEventById(eventId: String): CoughEvent?

    /**
     * Changes the [eventType] of a non-deleted event and atomically recounts both the
     * old and new daily_counts buckets.
     *
     * Count-relevant: decrements the old event type's daily bucket and increments the new one.
     *
     * @return [Result.success] on completion, or failure with [CoughCounterError.StorageWriteFailed].
     */
    suspend fun updateEventType(eventId: String, newType: EventType): Result<Unit>

    /**
     * Restores (un-soft-deletes) the event identified by [eventId] and recounts the affected
     * daily aggregate. If the event is already active this is a no-op that returns [Result.success].
     *
     * @return [Result.success] on completion, or failure with [CoughCounterError.StorageWriteFailed].
     */
    suspend fun restoreEvent(eventId: String): Result<Unit>

    /**
     * Returns the absolute file paths of all soft-deleted events that have a snippet.
     * Used by the retention manager to protect files that may still be restored via undo.
     */
    suspend fun getSoftDeletedSnippetPaths(): List<String>
}
