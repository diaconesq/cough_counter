package com.coughcounter.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.EventLabel
import kotlinx.coroutines.flow.Flow

/**
 * Room DAO for [CoughEvent] rows.
 *
 * All mutating queries are designed to be called within a [androidx.room.withTransaction] block
 * managed by the repository layer, ensuring INV-1 consistency between cough_events and
 * daily_counts at every commit boundary.
 */
@Dao
interface CoughEventDao {

    /**
     * Inserts a new event row. Uses [OnConflictStrategy.ABORT] so that a duplicate primary key
     * causes a constraint exception, which the repository maps to STORAGE_WRITE_FAILED.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(event: CoughEvent)

    /**
     * Soft-deletes the event with the given [id] if it is not already deleted.
     * Returns the number of rows actually updated (0 = not found or already deleted, 1 = deleted).
     */
    @Query(
        "UPDATE cough_events " +
        "SET is_deleted = 1, updated_at_epoch_ms = :nowMs " +
        "WHERE id = :id AND is_deleted = 0"
    )
    suspend fun softDelete(id: String, nowMs: Long): Int

    /**
     * Restores (un-soft-deletes) the event with the given [id].
     * Returns the number of rows actually updated (0 = not found, 1 = restored).
     */
    @Query(
        "UPDATE cough_events " +
        "SET is_deleted = 0, updated_at_epoch_ms = :nowMs " +
        "WHERE id = :id"
    )
    suspend fun restore(id: String, nowMs: Long): Int

    /** Returns the event row regardless of [CoughEvent.isDeleted] status, or null if not found. */
    @Query("SELECT * FROM cough_events WHERE id = :id")
    suspend fun getById(id: String): CoughEvent?

    /**
     * Returns the count of non-deleted events attributed to [localDate] with [eventType].
     * Used to recompute daily_counts after any mutation.
     */
    @Query(
        "SELECT COUNT(*) FROM cough_events " +
        "WHERE local_date = :localDate AND event_type = :eventType AND is_deleted = 0"
    )
    suspend fun countNonDeletedForDate(localDate: String, eventType: String): Int

    /**
     * Updates the free-text [note] for a non-deleted event.
     * Returns 1 on success, 0 if the event is not found or already deleted.
     * Does not touch daily_counts (note edits are count-neutral).
     */
    @Query(
        "UPDATE cough_events " +
        "SET note = :note, updated_at_epoch_ms = :nowMs " +
        "WHERE id = :id AND is_deleted = 0"
    )
    suspend fun updateNote(id: String, note: String?, nowMs: Long): Int

    /**
     * Live Flow of all non-deleted events for [localDate], ordered by detection timestamp
     * ascending. Emits a new list whenever the underlying data changes.
     */
    @Query(
        "SELECT * FROM cough_events " +
        "WHERE local_date = :localDate AND is_deleted = 0 " +
        "ORDER BY detected_at_epoch_ms ASC"
    )
    fun observeEventsForDate(localDate: String): Flow<List<CoughEvent>>

    // ── Detection-review queries (schema v3) ──────────────────────────────────

    /**
     * Persists a [label] triage decision for the event identified by [id].
     * Count-neutral: does not affect daily_counts.
     */
    @Query("UPDATE cough_events SET label = :label WHERE id = :id")
    suspend fun updateLabel(id: String, label: EventLabel)

    /**
     * Changes the [eventType] of a non-deleted event.
     * Count-relevant: the caller must recount both the old and new event-type buckets.
     * Returns 1 on success, 0 if the event is not found or already deleted.
     * Pass [eventType] as the enum's [name] string (e.g. `EventType.THROAT_CLEAR.name`).
     */
    @Query(
        "UPDATE cough_events " +
        "SET event_type = :eventType, updated_at_epoch_ms = :nowMs " +
        "WHERE id = :id AND is_deleted = 0"
    )
    suspend fun updateEventType(id: String, eventType: String, nowMs: Long): Int

    /**
     * Records the app-private storage [path] of the WAV clip for the event identified by [id].
     */
    @Query("UPDATE cough_events SET snippet_path = :path WHERE id = :id")
    suspend fun updateSnippetPath(id: String, path: String)

    /**
     * Clears the `snippet_path` field for every event whose current value equals [path].
     * Called by [com.coughcounter.data.audio.SnippetRetentionManager] after it deletes a clip
     * from disk so the database no longer references a non-existent file.
     *
     * @return The number of rows updated (0 if no event referenced [path]).
     */
    @Query("UPDATE cough_events SET snippet_path = NULL WHERE snippet_path = :path")
    suspend fun clearSnippetPath(path: String): Int

    /**
     * Live Flow of all non-deleted events that have been given a triage decision (i.e. not
     * [EventLabel.UNREVIEWED]), ordered by detection timestamp ascending.
     * Used to drive the ML-training export pipeline.
     */
    @Query(
        "SELECT * FROM cough_events " +
        "WHERE label != 'UNREVIEWED' AND is_deleted = 0 " +
        "ORDER BY detected_at_epoch_ms ASC"
    )
    fun getEventsForExport(): Flow<List<CoughEvent>>

    /**
     * Returns the absolute file paths of all soft-deleted events that have a snippet.
     * Used by [com.coughcounter.data.audio.SnippetRetentionManager] to protect files that
     * may still be restored via undo.
     */
    @Query("SELECT snippet_path FROM cough_events WHERE is_deleted = 1 AND snippet_path IS NOT NULL")
    suspend fun getSoftDeletedSnippetPaths(): List<String>
}
