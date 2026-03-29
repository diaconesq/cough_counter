package com.coughcounter.data.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import com.coughcounter.domain.EventType

/**
 * Materialized daily aggregate of non-deleted [CoughEvent] rows for a single calendar date
 * **and event type** (one row per date/type combination).
 *
 * This table acts as a read-optimised cache; [count] must always equal:
 *   SELECT COUNT(*) FROM cough_events
 *     WHERE local_date = :localDate AND event_type = :eventType AND is_deleted = 0
 *
 * Composite primary key: (local_date, event_type) — one row per date per event type.
 *
 * Invariant enforcement: every insert, soft-delete, or timestamp-edit mutation on [CoughEvent]
 * must atomically recompute and overwrite the affected [DailyCount] row(s) within the same
 * Room database transaction.
 *
 * See docs/data/event-daily-contract.md for full schema, invariants, and mutation rules.
 */
@Entity(tableName = "daily_counts", primaryKeys = ["local_date", "event_type"])
data class DailyCount(

    /**
     * ISO-8601 calendar date (YYYY-MM-DD, device local timezone). Part of composite PK.
     * Matches the [CoughEvent.localDate] grouping key.
     */
    @ColumnInfo(name = "local_date")
    val localDate: String,

    /**
     * Event type for this aggregate row. Part of composite PK.
     * Stored as the enum name string via [com.coughcounter.data.db.Converters].
     */
    @ColumnInfo(name = "event_type")
    val eventType: EventType,

    /**
     * Number of non-deleted events attributed to [localDate] of this [eventType]. Must be >= 0.
     * Enforced at the repository layer; the database schema constraint is advisory only.
     */
    @ColumnInfo(name = "count")
    val count: Int,

    /**
     * Unix epoch timestamp in milliseconds of the last time this aggregate was recomputed.
     * Exposed as the `daily_count_updated_at` latency telemetry probe required by T10.
     */
    @ColumnInfo(name = "updated_at_epoch_ms")
    val updatedAtEpochMs: Long,
)
