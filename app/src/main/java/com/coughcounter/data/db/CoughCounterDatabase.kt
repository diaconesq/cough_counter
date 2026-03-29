package com.coughcounter.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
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
 * adds event_type column to cough_events. [MIGRATION_1_2] handles the v1→v2 upgrade path.
 * Version 3 adds label, snippet_path, and features_json columns for ML training-data review.
 * [MIGRATION_2_3] handles the v2→v3 upgrade path.
 *
 * Instantiation is handled by the Hilt [com.coughcounter.data.di.DataModule]; callers should
 * always obtain DAO references via that module rather than constructing the database directly.
 */
@Database(
    entities = [CoughEvent::class, DailyCount::class],
    version = 3,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class CoughCounterDatabase : RoomDatabase() {

    /** Returns the DAO for reading and writing [CoughEvent] rows. */
    abstract fun coughEventDao(): CoughEventDao

    /** Returns the DAO for reading and writing [DailyCount] rows. */
    abstract fun dailyCountDao(): DailyCountDao

    companion object {

        /**
         * Room migration from schema version 1 to 2.
         *
         * Changes applied:
         * - `cough_events`: adds `event_type` TEXT NOT NULL DEFAULT 'COUGH' column.
         * - `daily_counts`: table recreated with composite primary key (local_date, event_type);
         *   existing rows are migrated with event_type = 'COUGH'.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // 1. Add event_type column to cough_events; default existing rows to COUGH.
                database.execSQL(
                    "ALTER TABLE `cough_events` ADD COLUMN `event_type` TEXT NOT NULL DEFAULT 'COUGH'"
                )

                // 2. Recreate daily_counts with the new composite PK.
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `daily_counts_new` (
                        `local_date` TEXT NOT NULL,
                        `event_type` TEXT NOT NULL,
                        `count` INTEGER NOT NULL,
                        `updated_at_epoch_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`local_date`, `event_type`)
                    )
                    """.trimIndent()
                )

                // 3. Copy existing rows, assigning event_type = 'COUGH' for all legacy rows.
                database.execSQL(
                    """
                    INSERT INTO `daily_counts_new`
                        (`local_date`, `event_type`, `count`, `updated_at_epoch_ms`)
                    SELECT `local_date`, 'COUGH', `count`, `updated_at_epoch_ms`
                    FROM `daily_counts`
                    """.trimIndent()
                )

                // 4. Replace old table.
                database.execSQL("DROP TABLE `daily_counts`")
                database.execSQL("ALTER TABLE `daily_counts_new` RENAME TO `daily_counts`")
            }
        }

        /**
         * Room migration from schema version 2 to 3.
         *
         * Changes applied:
         * - `cough_events`: adds `label` TEXT NOT NULL DEFAULT 'UNREVIEWED' column.
         * - `cough_events`: adds `snippet_path` TEXT (nullable) column.
         * - `cough_events`: adds `features_json` TEXT (nullable) column.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cough_events ADD COLUMN label TEXT NOT NULL DEFAULT 'UNREVIEWED'")
                db.execSQL("ALTER TABLE cough_events ADD COLUMN snippet_path TEXT")
                db.execSQL("ALTER TABLE cough_events ADD COLUMN features_json TEXT")
            }
        }
    }
}
