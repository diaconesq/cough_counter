package com.coughcounter.data.db

import androidx.room.TypeConverter
import com.coughcounter.domain.EventType

/**
 * Room TypeConverters for domain types that cannot be stored directly by Room.
 *
 * Must be registered on [CoughCounterDatabase] via `@TypeConverters(Converters::class)`.
 */
class Converters {
    @TypeConverter fun fromEventType(value: EventType): String = value.name
    @TypeConverter fun toEventType(value: String): EventType = EventType.valueOf(value)
}
