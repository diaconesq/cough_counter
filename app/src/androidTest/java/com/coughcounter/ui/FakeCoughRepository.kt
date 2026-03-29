package com.coughcounter.ui

import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.CoughSource
import com.coughcounter.data.model.DailyCount
import com.coughcounter.data.model.EventLabel
import com.coughcounter.data.repository.CoughRepository
import com.coughcounter.domain.EventType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * In-memory fake [CoughRepository] for UI tests.
 *
 * - [setEvents] seeds the event list for a given date.
 * - [reset] clears all state between tests.
 * - Call-tracking fields ([softDeletedIds], [editedNotes], [editedTimestamps]) allow
 *   tests to assert that mutations were dispatched.
 */
class FakeCoughRepository : CoughRepository {

    private val _events = MutableStateFlow<List<CoughEvent>>(emptyList())

    // ── call-tracking ──────────────────────────────────────────────────────────
    val softDeletedIds = mutableListOf<String>()
    val editedNotes = mutableListOf<Pair<String, String?>>()
    val editedTimestamps = mutableListOf<Pair<String, Long>>()
    val updatedLabels = mutableListOf<Pair<String, EventLabel>>()
    val updatedSnippetPaths = mutableListOf<Pair<String, String>>()
    /** Set to true when [insertEvent] is called with [CoughSource.MANUAL] (i.e. an undo-delete). */
    var undoDeleteCalled: Boolean = false

    // ── test helpers ───────────────────────────────────────────────────────────

    /** Replace the in-memory event list. */
    fun setEvents(events: List<CoughEvent>) {
        _events.value = events
    }

    /** Reset all state — call from @Before to isolate tests. */
    fun reset() {
        _events.value = emptyList()
        softDeletedIds.clear()
        editedNotes.clear()
        editedTimestamps.clear()
        updatedLabels.clear()
        updatedSnippetPaths.clear()
        undoDeleteCalled = false
    }

    // ── CoughRepository ────────────────────────────────────────────────────────

    override suspend fun insertEvent(
        detectedAtEpochMs: Long,
        source: CoughSource,
        confidence: Float?,
        note: String?,
        eventType: EventType,
    ): Result<CoughEvent> {
        if (source == CoughSource.MANUAL) {
            undoDeleteCalled = true
        }
        val localDate = Instant.ofEpochMilli(detectedAtEpochMs)
            .atZone(ZoneId.systemDefault())
            .toLocalDate()
            .toString()
        val event = CoughEvent(
            id = UUID.randomUUID().toString(),
            detectedAtEpochMs = detectedAtEpochMs,
            localDate = localDate,
            source = source,
            confidence = confidence,
            note = note,
            eventType = eventType,
            isDeleted = false,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        _events.value = _events.value + event
        return Result.success(event)
    }

    override suspend fun softDeleteEvent(eventId: String): Result<Unit> {
        softDeletedIds.add(eventId)
        _events.value = _events.value.map { e ->
            if (e.id == eventId) e.copy(isDeleted = true) else e
        }
        return Result.success(Unit)
    }

    override suspend fun editTimestamp(
        originalId: String,
        correctedEpochMs: Long,
        source: CoughSource,
        confidence: Float?,
        note: String?,
    ): Result<CoughEvent> {
        editedTimestamps.add(originalId to correctedEpochMs)
        val original = _events.value.find { it.id == originalId }
            ?: return Result.failure(Exception("Not found: $originalId"))
        val newLocalDate = Instant.ofEpochMilli(correctedEpochMs)
            .atZone(ZoneId.systemDefault())
            .toLocalDate()
            .toString()
        val newEvent = CoughEvent(
            id = UUID.randomUUID().toString(),
            detectedAtEpochMs = correctedEpochMs,
            localDate = newLocalDate,
            source = source,
            confidence = confidence,
            note = note,
            eventType = original.eventType,
            isDeleted = false,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        _events.value = _events.value
            .map { e -> if (e.id == originalId) e.copy(isDeleted = true) else e } + newEvent
        return Result.success(newEvent)
    }

    override suspend fun editNote(eventId: String, newNote: String?): Result<Unit> {
        editedNotes.add(eventId to newNote)
        _events.value = _events.value.map { e ->
            if (e.id == eventId) e.copy(note = newNote) else e
        }
        return Result.success(Unit)
    }

    override fun observeEventsForDate(localDate: String): Flow<List<CoughEvent>> =
        _events.map { list ->
            list.filter { it.localDate == localDate && !it.isDeleted }
        }

    override fun getDailyCount(date: String, eventType: EventType): Flow<DailyCount?> =
        _events.map { list ->
            val count = list.count { it.localDate == date && it.eventType == eventType && !it.isDeleted }
            if (count > 0 || list.any { it.localDate == date && it.eventType == eventType }) {
                DailyCount(
                    localDate = date,
                    eventType = eventType,
                    count = count,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
            } else null
        }

    override fun getTotalDailyCount(date: String): Flow<Int> =
        _events.map { list ->
            list.count { it.localDate == date && !it.isDeleted }
        }

    override fun observeAllDailyCounts(): Flow<List<DailyCount>> =
        _events.map { list ->
            list
                .filter { !it.isDeleted }
                .groupBy { it.localDate to it.eventType }
                .map { (key, events) ->
                    DailyCount(
                        localDate = key.first,
                        eventType = key.second,
                        count = events.size,
                        updatedAtEpochMs = System.currentTimeMillis(),
                    )
                }
                .sortedByDescending { it.localDate }
        }

    // ── Detection-review / export stubs (Wave 2) ──────────────────────────────

    override suspend fun updateEventLabel(eventId: String, label: EventLabel) {
        updatedLabels.add(eventId to label)
        _events.value = _events.value.map { e ->
            if (e.id == eventId) e.copy(label = label) else e
        }
    }

    override suspend fun updateEventSnippetPath(eventId: String, path: String) {
        updatedSnippetPaths.add(eventId to path)
        _events.value = _events.value.map { e ->
            if (e.id == eventId) e.copy(snippetPath = path) else e
        }
    }

    override fun getEventsForExport(): Flow<List<CoughEvent>> =
        _events.map { list ->
            list.filter { !it.isDeleted && it.label != EventLabel.UNREVIEWED }
                .sortedBy { it.detectedAtEpochMs }
        }

    override suspend fun getEventById(eventId: String): CoughEvent? =
        _events.value.find { it.id == eventId }
}
