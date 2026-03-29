package com.coughcounter.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.coughcounter.data.model.DailyCount
import kotlinx.coroutines.flow.Flow

/**
 * Room DAO for [DailyCount] rows.
 *
 * The [DailyCount] table now has a composite primary key (local_date, event_type), meaning one
 * row exists per calendar date per [com.coughcounter.domain.EventType]. All writes take a
 * fully-constructed [DailyCount] whose [DailyCount.count] was computed within the same transaction
 * scope by the repository (via [CoughEventDao.countNonDeletedForDate]).
 *
 * Using [OnConflictStrategy.REPLACE] avoids any dependency on SQLite UPSERT syntax (3.24+),
 * ensuring compatibility with all [android.os.Build.VERSION_CODES.O]+ devices.
 */
@Dao
interface DailyCountDao {

    /**
     * Inserts or fully replaces the daily aggregate row for (localDate, eventType).
     *
     * On first insert for a (date, type) pair this creates the row; on conflict it deletes the
     * old row and inserts the new one — effectively overwriting [DailyCount.count] and
     * [DailyCount.updatedAtEpochMs].
     *
     * The [DailyCount.count] value MUST be computed inside the same database transaction to
     * satisfy INV-1.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWithCount(dailyCount: DailyCount)

    /**
     * Returns the current aggregate row for ([localDate], [eventType]), or null if none exists.
     */
    @Query("SELECT * FROM daily_counts WHERE local_date = :localDate AND event_type = :eventType")
    suspend fun getForDate(localDate: String, eventType: String): DailyCount?

    /**
     * Live Flow of the daily aggregate for ([localDate], [eventType]).
     * Emits null when no row has been created for that (date, type) pair yet.
     */
    @Query("SELECT * FROM daily_counts WHERE local_date = :localDate AND event_type = :eventType")
    fun observeForDate(localDate: String, eventType: String): Flow<DailyCount?>

    /** Live Flow of all daily aggregates, newest date first. */
    @Query("SELECT * FROM daily_counts ORDER BY local_date DESC")
    fun observeAll(): Flow<List<DailyCount>>
}
