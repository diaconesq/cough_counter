package com.coughcounter.data.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Materialized daily aggregate of non-deleted [CoughEvent] rows for a single calendar date.
 *
 * This table acts as a read-optimised cache; [count] must always equal:
 *   SELECT COUNT(*) FROM cough_events WHERE local_date = :localDate AND is_deleted = 0
 *
 * Invariant enforcement: every insert, soft-delete, or timestamp-edit mutation on [CoughEvent]
 * must atomically recompute and overwrite the affected [DailyCount] row(s) within the same
 * Room database transaction.
 *
 * See docs/data/event-daily-contract.md for full schema, invariants, and mutation rules.
 */
@Entity(tableName = "daily_counts")
data class DailyCount(

    /**
     * ISO-8601 calendar date (YYYY-MM-DD, device local timezone). Primary key; one row per day.
     * Matches the [CoughEvent.localDate] grouping key.
     */
    @PrimaryKey
    @ColumnInfo(name = "local_date")
    val localDate: String,

    /**
     * Number of non-deleted cough events attributed to [localDate]. Must be >= 0.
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
