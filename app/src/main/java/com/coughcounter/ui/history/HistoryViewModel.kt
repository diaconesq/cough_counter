package com.coughcounter.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.CoughSource
import com.coughcounter.data.repository.CoughRepository
import com.coughcounter.domain.EventType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject

/**
 * ViewModel for the History screen and the Correction bottom sheet.
 *
 * Owns the selected date, derives the event list and daily summary via [CoughRepository] flows,
 * and exposes mutation helpers (delete, undo, update) that delegate straight to the repository.
 * No android.* imports — all types are from the domain or java.time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HistoryViewModel @Inject constructor(
    private val repository: CoughRepository,
) : ViewModel() {

    private val dateFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    private val _selectedDate = MutableStateFlow(LocalDate.now())

    /** Currently visible calendar date. Default: today. */
    val selectedDate: StateFlow<LocalDate> = _selectedDate

    /**
     * Non-deleted events for [selectedDate], sorted most-recent first.
     * Reacts live to repository changes.
     */
    val events: StateFlow<List<CoughEvent>> = _selectedDate
        .flatMapLatest { date ->
            repository.observeEventsForDate(date.format(dateFormatter))
                .map { list -> list.sortedByDescending { it.detectedAtEpochMs } }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    /** Aggregated cough + throat-clear counts for [selectedDate]. */
    val dailySummary: StateFlow<DailySummary> = _selectedDate
        .flatMapLatest { date ->
            val dateStr = date.format(dateFormatter)
            combine(
                repository.getDailyCount(dateStr, EventType.COUGH),
                repository.getDailyCount(dateStr, EventType.THROAT_CLEAR),
            ) { cough, throat ->
                DailySummary(
                    coughCount = cough?.count ?: 0,
                    throatClearCount = throat?.count ?: 0,
                )
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = DailySummary(0, 0),
        )

    /** Change the date shown on the History screen. */
    fun selectDate(date: LocalDate) {
        _selectedDate.value = date
    }

    /** Soft-deletes the event identified by [eventId]. */
    fun deleteEvent(eventId: String) {
        viewModelScope.launch {
            repository.softDeleteEvent(eventId)
        }
    }

    /**
     * Re-inserts [event] as a MANUAL event (undo of a soft-delete).
     * A new UUID is generated — the original row remains soft-deleted per the contract.
     */
    fun undoDelete(event: CoughEvent) {
        viewModelScope.launch {
            repository.insertEvent(
                detectedAtEpochMs = event.detectedAtEpochMs,
                source = CoughSource.MANUAL,
                confidence = event.confidence,
                note = event.note,
                eventType = event.eventType,
            )
        }
    }

    /**
     * Applies a timestamp and/or note correction to [eventId].
     *
     * - [newTimestampMs] non-null → calls [CoughRepository.editTimestamp] (delete+re-insert).
     * - [newTimestampMs] null → calls [CoughRepository.editNote] only.
     */
    fun updateEvent(eventId: String, newTimestampMs: Long?, newNote: String?) {
        viewModelScope.launch {
            if (newTimestampMs != null) {
                repository.editTimestamp(
                    originalId = eventId,
                    correctedEpochMs = newTimestampMs,
                    source = CoughSource.MANUAL,
                    note = newNote,
                )
            } else {
                repository.editNote(eventId, newNote)
            }
        }
    }
}
