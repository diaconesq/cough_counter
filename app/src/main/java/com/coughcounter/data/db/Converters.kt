package com.coughcounter.data.db

import androidx.room.TypeConverter
import com.coughcounter.domain.EventType
import com.coughcounter.data.model.EventLabel

/**
 * Room TypeConverters for domain types that cannot be stored directly by Room.
 *
 * Must be registered on [CoughCounterDatabase] via `@TypeConverters(Converters::class)`.
 */
class Converters {
    @TypeConverter fun fromEventType(value: EventType): String = value.name
    @TypeConverter fun toEventType(value: String): EventType = EventType.valueOf(value)

    @TypeConverter fun fromEventLabel(value: EventLabel): String = value.name
    @TypeConverter fun toEventLabel(value: String): EventLabel = EventLabel.valueOf(value)
}
