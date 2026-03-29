package com.coughcounter.ui.history

import android.media.MediaPlayer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.CoughSource
import com.coughcounter.data.model.EventLabel
import com.coughcounter.data.repository.CoughRepository
import com.coughcounter.domain.EventType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject

/**
 * ViewModel for the History screen and the Correction bottom sheet.
 *
 * Owns the selected date, derives the event list and daily summary via [CoughRepository] flows,
 * and exposes mutation helpers (delete, undo, update) that delegate straight to the repository.
 *
 * Also manages snippet playback via [MediaPlayer] and exposes [snippetPlaybackState] for the UI.
 * MediaPlayer operations run on [Dispatchers.Main] as required by the Android framework.
 * The player is released in [onCleared] to prevent resource leaks.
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

    // ── Snippet playback ──────────────────────────────────────────────────────

    private val _snippetPlaybackState =
        MutableStateFlow<SnippetPlaybackState>(SnippetPlaybackState.Idle)

    /** Current playback state of the audio snippet player. */
    val snippetPlaybackState: StateFlow<SnippetPlaybackState> =
        _snippetPlaybackState.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var progressTickerJob: Job? = null

    // ── Date selection ────────────────────────────────────────────────────────

    /** Change the date shown on the History screen. */
    fun selectDate(date: LocalDate) {
        _selectedDate.value = date
    }

    // ── Event mutations ───────────────────────────────────────────────────────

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

    /**
     * Records a triage [label] decision for the event identified by [eventId].
     *
     * Delegates to [CoughRepository.updateEventLabel]; the [events] flow reacts automatically
     * because [observeEventsForDate] is backed by a Room Flow that re-emits on any row change.
     */
    fun labelEvent(eventId: String, label: EventLabel) {
        viewModelScope.launch {
            repository.updateEventLabel(eventId, label)
        }
    }

    // ── Playback actions ──────────────────────────────────────────────────────

    /**
     * Starts playing the WAV clip at [snippetPath] for the event identified by [eventId].
     *
     * Emits [SnippetPlaybackState.Loading] immediately, then transitions to
     * [SnippetPlaybackState.Playing] once the [MediaPlayer] is prepared.
     * Emits [SnippetPlaybackState.Error] if the file does not exist on disk or preparation fails.
     *
     * MediaPlayer operations are dispatched to [Dispatchers.Main] as required by Android.
     */
    fun playSnippet(eventId: String, snippetPath: String) {
        viewModelScope.launch {
            // Stop any existing playback first
            releasePlayer()

            if (!File(snippetPath).exists()) {
                _snippetPlaybackState.value =
                    SnippetPlaybackState.Error(eventId, "Snippet file not found: $snippetPath")
                return@launch
            }

            _snippetPlaybackState.value = SnippetPlaybackState.Loading(eventId)

            withContext(Dispatchers.Main) {
                try {
                    val player = MediaPlayer().also { mediaPlayer = it }
                    player.setDataSource(snippetPath)
                    player.setOnCompletionListener {
                        _snippetPlaybackState.value = SnippetPlaybackState.Idle
                        progressTickerJob?.cancel()
                    }
                    player.setOnErrorListener { _, what, extra ->
                        _snippetPlaybackState.value = SnippetPlaybackState.Error(
                            eventId,
                            "MediaPlayer error: what=$what extra=$extra",
                        )
                        progressTickerJob?.cancel()
                        true
                    }
                    player.prepare()
                    player.start()

                    val durationMs = player.duration.toLong()
                    _snippetPlaybackState.value =
                        SnippetPlaybackState.Playing(eventId, 0L, durationMs)

                    startProgressTicker(eventId, durationMs)
                } catch (e: Exception) {
                    releasePlayer()
                    _snippetPlaybackState.value =
                        SnippetPlaybackState.Error(eventId, e.message ?: "Unknown playback error")
                }
            }
        }
    }

    /**
     * Pauses the currently playing snippet.
     * No-op if the current state is not [SnippetPlaybackState.Playing].
     */
    fun pauseSnippet() {
        val current = _snippetPlaybackState.value as? SnippetPlaybackState.Playing ?: return
        progressTickerJob?.cancel()
        viewModelScope.launch(Dispatchers.Main) {
            mediaPlayer?.pause()
            _snippetPlaybackState.value =
                SnippetPlaybackState.Paused(current.eventId, current.progressMs)
        }
    }

    /**
     * Stops playback and resets state to [SnippetPlaybackState.Idle].
     */
    fun stopSnippet() {
        viewModelScope.launch(Dispatchers.Main) {
            releasePlayer()
            _snippetPlaybackState.value = SnippetPlaybackState.Idle
        }
    }

    // ── Internal helpers ──────────────────────────────────────────────────────

    /**
     * Launches a coroutine that updates [_snippetPlaybackState] with the current playback
     * position every 100 ms while the player is in the [SnippetPlaybackState.Playing] state.
     */
    private fun startProgressTicker(eventId: String, durationMs: Long) {
        progressTickerJob?.cancel()
        progressTickerJob = viewModelScope.launch {
            while (true) {
                delay(100)
                val state = _snippetPlaybackState.value
                if (state !is SnippetPlaybackState.Playing) break
                val player = mediaPlayer ?: break
                val progress = withContext(Dispatchers.Main) {
                    if (player.isPlaying) player.currentPosition.toLong() else null
                }
                if (progress == null) break
                _snippetPlaybackState.value =
                    SnippetPlaybackState.Playing(eventId, progress, durationMs)
            }
        }
    }

    /** Stops the ticker, stops and releases the [MediaPlayer], nulls the reference. */
    private suspend fun releasePlayer() {
        progressTickerJob?.cancel()
        progressTickerJob = null
        withContext(Dispatchers.Main) {
            mediaPlayer?.apply {
                if (isPlaying) stop()
                release()
            }
            mediaPlayer = null
        }
    }

    override fun onCleared() {
        super.onCleared()
        viewModelScope.launch(Dispatchers.Main) {
            releasePlayer()
        }
    }
}
