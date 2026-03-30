package com.coughcounter.ui.history

import android.media.MediaPlayer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.CoughSource
import com.coughcounter.data.model.EventLabel
import com.coughcounter.data.repository.CoughRepository
import com.coughcounter.domain.EventType
import com.coughcounter.monitoring.PlaybackSuppressionSignal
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlin.math.sqrt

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
    private val playbackSuppression: PlaybackSuppressionSignal,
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

    private val _snippetWaveforms = MutableStateFlow<Map<String, List<Float>>>(emptyMap())

    /**
     * Parsed waveform amplitude bars (0.0–1.0) keyed by event ID.
     * Populated when a snippet is loaded for playback.
     */
    val snippetWaveforms: StateFlow<Map<String, List<Float>>> = _snippetWaveforms.asStateFlow()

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

    /**
     * Changes the [EventType] of the event identified by [eventId].
     * Atomically recounts both daily_counts buckets for the affected date.
     * Also auto-labels the event as [EventLabel.TRUE_POSITIVE] — changing the type confirms it's a real event.
     */
    fun updateEventType(eventId: String, newType: EventType) {
        viewModelScope.launch {
            repository.updateEventType(eventId, newType)
            // Only auto-confirm as TP for detector events — Manual (FN) entries keep their label
            val currentLabel = events.value.find { it.id == eventId }?.label
            if (currentLabel != EventLabel.FALSE_NEGATIVE) {
                repository.updateEventLabel(eventId, EventLabel.TRUE_POSITIVE)
            }
        }
    }

    // ── Playback actions ──────────────────────────────────────────────────────

    /**
     * Starts playing the WAV clip at [snippetPath] for the event identified by [eventId].
     *
     * Parses the waveform on IO (populates [snippetWaveforms]) then auto-seeks to
     * `max(0, peakMs − 2000 ms)` so the loudest moment is centred in the clip.
     *
     * Emits [SnippetPlaybackState.Loading] immediately, transitions to
     * [SnippetPlaybackState.Playing] once prepared.
     */

    /** Pre-loads the waveform for [eventId] if not already cached. Safe to call repeatedly. */
    fun preloadWaveform(eventId: String, snippetPath: String) {
        if (_snippetWaveforms.value.containsKey(eventId)) return
        viewModelScope.launch {
            val bars = parseWaveform(snippetPath)
            if (bars.isNotEmpty()) {
                _snippetWaveforms.value = _snippetWaveforms.value + (eventId to bars)
            }
        }
    }

    fun playSnippet(eventId: String, snippetPath: String) {
        viewModelScope.launch {
            releasePlayer()

            if (!File(snippetPath).exists()) {
                _snippetPlaybackState.value =
                    SnippetPlaybackState.Error(eventId, "Snippet file not found: $snippetPath")
                return@launch
            }

            playbackSuppression.suppress()
            _snippetPlaybackState.value = SnippetPlaybackState.Loading(eventId)

            // Parse waveform on IO thread so Main thread is never blocked.
            val waveformBars = parseWaveform(snippetPath)
            if (waveformBars.isNotEmpty()) {
                _snippetWaveforms.value = _snippetWaveforms.value + (eventId to waveformBars)
            }

            withContext(Dispatchers.Main) {
                try {
                    val player = MediaPlayer().also { mediaPlayer = it }
                    player.setDataSource(snippetPath)
                    player.setOnCompletionListener {
                        playbackSuppression.resume()
                        _snippetPlaybackState.value = SnippetPlaybackState.Idle
                        progressTickerJob?.cancel()
                    }
                    player.setOnErrorListener { _, what, extra ->
                        playbackSuppression.resume()
                        _snippetPlaybackState.value = SnippetPlaybackState.Error(
                            eventId,
                            "MediaPlayer error: what=$what extra=$extra",
                        )
                        progressTickerJob?.cancel()
                        true
                    }
                    player.prepare()

                    val durationMs = player.duration.toLong()

                    // Auto-seek to peak − 2 s
                    val seekMs = if (waveformBars.isNotEmpty() && durationMs > 0L) {
                        val peakBar = waveformBars.indexOf(waveformBars.max())
                        val peakMs = (peakBar.toLong() * durationMs) / waveformBars.size
                        maxOf(0L, peakMs - 2_000L)
                    } else 0L

                    if (seekMs > 0L) {
                        player.seekTo(seekMs.toInt())
                    }

                    player.start()
                    _snippetPlaybackState.value =
                        SnippetPlaybackState.Playing(eventId, seekMs, durationMs)
                    startProgressTicker(eventId, durationMs)
                } catch (e: Exception) {
                    playbackSuppression.resume()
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
        playbackSuppression.resume()
        viewModelScope.launch(Dispatchers.Main) {
            mediaPlayer?.pause()
            _snippetPlaybackState.value =
                SnippetPlaybackState.Paused(current.eventId, current.progressMs, current.durationMs)
        }
    }

    /**
     * Stops playback and resets state to [SnippetPlaybackState.Idle].
     */
    fun stopSnippet() {
        playbackSuppression.resume()
        viewModelScope.launch(Dispatchers.Main) {
            releasePlayer()
            _snippetPlaybackState.value = SnippetPlaybackState.Idle
        }
    }

    /**
     * Resumes a paused snippet from where it left off.
     * No-op if the current state is not [SnippetPlaybackState.Paused].
     */
    fun resumeSnippet() {
        val current = _snippetPlaybackState.value as? SnippetPlaybackState.Paused ?: return
        viewModelScope.launch(Dispatchers.Main) {
            mediaPlayer?.let { player ->
                playbackSuppression.suppress()
                player.start()
                _snippetPlaybackState.value =
                    SnippetPlaybackState.Playing(current.eventId, current.progressMs, current.durationMs)
                startProgressTicker(current.eventId, current.durationMs)
            }
        }
    }

    /**
     * Seeks the active or paused snippet to [positionMs].
     * No-op if no snippet is loaded.
     */
    fun seekSnippet(positionMs: Long) {
        val current = _snippetPlaybackState.value
        viewModelScope.launch(Dispatchers.Main) {
            val player = mediaPlayer ?: return@launch
            player.seekTo(positionMs.toInt())
            when (current) {
                is SnippetPlaybackState.Playing ->
                    _snippetPlaybackState.value =
                        SnippetPlaybackState.Playing(current.eventId, positionMs, current.durationMs)
                is SnippetPlaybackState.Paused ->
                    _snippetPlaybackState.value =
                        SnippetPlaybackState.Paused(current.eventId, positionMs, current.durationMs)
                else -> Unit
            }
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

    /**
     * Reads the WAV file at [snippetPath] (16 kHz mono 16-bit PCM, 44-byte header) and returns
     * [numBars] normalised amplitude values (0.0–1.0) suitable for waveform visualisation.
     *
     * Returns an empty list if the file cannot be read or has insufficient samples.
     * Always runs on [Dispatchers.IO].
     */
    private suspend fun parseWaveform(snippetPath: String, numBars: Int = 60): List<Float> =
        withContext(Dispatchers.IO) {
            runCatching {
                val bytes = File(snippetPath).readBytes()
                val headerSize = 44
                if (bytes.size <= headerSize) return@runCatching emptyList<Float>()

                val numSamples = (bytes.size - headerSize) / 2  // 16-bit PCM
                if (numSamples < numBars) return@runCatching emptyList<Float>()

                val samplesPerBar = numSamples / numBars
                val rms = FloatArray(numBars)
                var maxRms = 0f

                for (bar in 0 until numBars) {
                    val byteStart = headerSize + bar * samplesPerBar * 2
                    var sumSq = 0.0
                    for (s in 0 until samplesPerBar) {
                        val idx = byteStart + s * 2
                        if (idx + 1 >= bytes.size) break
                        val raw = (bytes[idx].toInt() and 0xFF) or (bytes[idx + 1].toInt() shl 8)
                        val signed = if (raw >= 32768) raw - 65536 else raw
                        sumSq += signed.toDouble() * signed.toDouble()
                    }
                    rms[bar] = sqrt(sumSq / samplesPerBar).toFloat()
                    if (rms[bar] > maxRms) maxRms = rms[bar]
                }

                if (maxRms > 0f) rms.map { it / maxRms } else rms.map { 0f }
            }.getOrDefault(emptyList())
        }

    override fun onCleared() {
        super.onCleared()
        playbackSuppression.resume()
        viewModelScope.launch(Dispatchers.Main) {
            releasePlayer()
        }
    }
}
