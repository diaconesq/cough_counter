package com.coughcounter.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.DailyCount

/**
 * Root Room database for the Cough Counter application.
 *
 * Contains two tables:
 * - `cough_events` – one row per detected or manually-entered cough, never physically deleted.
 * - `daily_counts` – materialised daily aggregate; always consistent with cough_events per INV-1.
 *
 * Schema migrations: version 2 adds composite PK (local_date, event_type) to daily_counts and
 * adds event_type column to cough_events. The builder uses fallbackToDestructiveMigration for
 * dev builds; a proper migration must be added before production release.
 *
 * Instantiation is handled by the Hilt [com.coughcounter.data.di.DataModule]; callers should
 * always obtain DAO references via that module rather than constructing the database directly.
 */
@Database(
    entities = [CoughEvent::class, DailyCount::class],
    version = 2,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class CoughCounterDatabase : RoomDatabase() {

    /** Returns the DAO for reading and writing [CoughEvent] rows. */
    abstract fun coughEventDao(): CoughEventDao

    /** Returns the DAO for reading and writing [DailyCount] rows. */
    abstract fun dailyCountDao(): DailyCountDao
}
