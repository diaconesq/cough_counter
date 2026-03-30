package com.coughcounter.ui.fncapture

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.coughcounter.data.audio.WavWriter
import com.coughcounter.data.model.CoughSource
import com.coughcounter.data.model.EventLabel
import com.coughcounter.data.repository.CoughRepository
import com.coughcounter.di.IoDispatcher
import com.coughcounter.domain.EventType
import com.coughcounter.monitoring.MissedCoughSignal
import com.coughcounter.monitoring.PlaybackSuppressionSignal
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.sqrt
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject

/**
 * ViewModel for [FnCaptureScreen].
 *
 * Observes [MissedCoughSignal] for the path of the 30-second WAV clip written by
 * [com.coughcounter.monitoring.MonitoringForegroundService] when it handles
 * ACTION_CAPTURE_MISSED_COUGH. The user scrubs the timeline to the position of the missed
 * cough, then taps "Mark Here" to:
 *  1. Extract a 4-second sub-clip centred on the marked position.
 *  2. Insert a [EventLabel.FALSE_NEGATIVE] [com.coughcounter.data.model.CoughEvent] with
 *     the reconstructed timestamp and the 4-second clip path.
 *  3. Delete the temporary 30-second pending WAV.
 */
@HiltViewModel
class FnCaptureViewModel @Inject constructor(
    private val repository: CoughRepository,
    private val missedCoughSignal: MissedCoughSignal,
    private val playbackSuppression: PlaybackSuppressionSignal,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {

    companion object {
        private const val TAG = "FnCaptureViewModel"

        /** 8 kHz sample rate used throughout the audio pipeline. */
        const val SAMPLE_RATE = 8_000

        /** Sub-clip half-duration: 2 000 ms on each side → 4 s total. */
        const val CLIP_HALF_DURATION_MS = 2_000L

        /** Byte size of a canonical 44-byte WAV RIFF header. */
        const val WAV_HEADER_SIZE = 44

        /** Duration of the ring-buffer capture in milliseconds. */
        const val CAPTURE_DURATION_MS = 30_000L
    }

    // ── Public state ──────────────────────────────────────────────────────────

    private val _wavPath = MutableStateFlow<String?>(null)

    /** Absolute path of the 30-second WAV clip, emitted once available from the service. */
    val wavPath: StateFlow<String?> = _wavPath.asStateFlow()

    private val _markedPositionMs = MutableStateFlow<Long?>(null)

    /** User-tapped position within the 30-second clip (milliseconds from start). */
    val markedPositionMs: StateFlow<Long?> = _markedPositionMs.asStateFlow()

    private val _isSaving = MutableStateFlow(false)

    /** True while the false-negative event is being persisted. */
    val isSaving: StateFlow<Boolean> = _isSaving.asStateFlow()

    private val _waveform = MutableStateFlow<List<Float>>(emptyList())

    /** Parsed waveform amplitude bars (0.0–1.0) for the 30-second capture clip. */
    val waveform: StateFlow<List<Float>> = _waveform.asStateFlow()

    private val _savedEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits once after a successful save; the UI should navigate back on collection. */
    val savedEvent: SharedFlow<Unit> = _savedEvent.asSharedFlow()

    private val _autoPlay = MutableSharedFlow<Long>(extraBufferCapacity = 1)

    /**
     * Emits a position (ms) when the UI should auto-start playback from that offset.
     * Fired once after the waveform peak is located on first load.
     */
    val autoPlay: SharedFlow<Long> = _autoPlay.asSharedFlow()

    // ── Init: observe MissedCoughSignal ───────────────────────────────────────

    init {
        viewModelScope.launch {
            missedCoughSignal.missedCoughCaptured.collect { path ->
                _wavPath.value = path
                launch {
                    val bars = parseWaveform(path)
                    _waveform.value = bars
                    // Auto-seek to peak amplitude bar, offset 2 s earlier so the
                    // cough onset is centred in the playback window.
                    if (bars.isNotEmpty()) {
                        val peakBar = bars.indexOf(bars.max())
                        val msPerBar = CAPTURE_DURATION_MS / bars.size
                        val startMs = (peakBar * msPerBar - 2000L).coerceAtLeast(0L)
                        _markedPositionMs.value = startMs
                        _autoPlay.tryEmit(startMs)
                    }
                }
            }
        }
    }

    // ── Public actions ────────────────────────────────────────────────────────

    /** Records the position (ms) the user tapped or scrubbed to on the timeline. */
    fun onPositionMarked(positionMs: Long) {
        _markedPositionMs.value = positionMs
    }

    /** Call when the in-screen MediaPlayer starts playing. */
    fun onPlaybackStarted() { playbackSuppression.suppress() }

    /** Call when the in-screen MediaPlayer pauses, stops, or is released. */
    fun onPlaybackStopped() { playbackSuppression.resume() }

    override fun onCleared() {
        super.onCleared()
        playbackSuppression.resume() // Safety: never leave suppression active after VM is gone
    }

    /**
     * Extracts a 4-second sub-clip, inserts a [EventLabel.FALSE_NEGATIVE] event, deletes the
     * temporary 30-second WAV, and emits [savedEvent].
     *
     * @param eventType Acoustic type to assign to the new event (default: [EventType.COUGH]).
     */
    fun saveAsFalseNegative(eventType: EventType = EventType.COUGH) {
        val path = _wavPath.value ?: return
        val markedMs = _markedPositionMs.value ?: 0L

        viewModelScope.launch {
            _isSaving.value = true
            try {
                // 1. Extract 4-second sub-clip centred on markedMs
                val subClipPath = extractSubClip(path, markedMs)

                // 2. Insert new CoughEvent — timestamp reconstructed as: now − 30s + markedMs
                val eventTimestamp = (System.currentTimeMillis() - CAPTURE_DURATION_MS + markedMs)
                    .coerceAtLeast(1L)

                val result = repository.insertEvent(
                    detectedAtEpochMs = eventTimestamp,
                    source = CoughSource.MANUAL,
                    confidence = 1.0f,
                    eventType = eventType,
                )

                result.onSuccess { event ->
                    repository.updateEventLabel(event.id, EventLabel.FALSE_NEGATIVE)
                    if (subClipPath != null) {
                        repository.updateEventSnippetPath(event.id, subClipPath)
                    }
                }

                // 3. Delete the temporary 30-second pending WAV
                withContext(ioDispatcher) {
                    runCatching { File(path).delete() }
                }

                // 4. Signal the UI to navigate back
                _savedEvent.tryEmit(Unit)
            } catch (e: Exception) {
                Log.w(TAG, "saveAsFalseNegative failed", e)
            } finally {
                _isSaving.value = false
            }
        }
    }

    /**
     * Cancels the capture workflow without saving.  Deletes the temporary 30-second WAV if
     * present to avoid orphaned files in app-private storage.
     */
    fun cancel() {
        viewModelScope.launch(ioDispatcher) {
            _wavPath.value?.let { p -> runCatching { File(p).delete() } }
        }
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    /**
     * Reads the 30-second WAV at [wavPath], extracts a 4-second window centred on [markedMs],
     * and writes the result to a new file named `fn_capture_{timestamp}.wav` in the same
     * directory.
     *
     * Edge-case handling: if [markedMs] is within 2 seconds of the clip start or end, the
     * window is clamped rather than zero-padded so the extracted file contains valid audio.
     *
     * @return Absolute path of the written sub-clip, or `null` on any I/O or parse error.
     */
    internal suspend fun extractSubClip(wavPath: String, markedMs: Long): String? =
        withContext(ioDispatcher) {
            try {
                val file = File(wavPath)
                val allBytes = file.readBytes()
                if (allBytes.size <= WAV_HEADER_SIZE) return@withContext null

                // Interpret PCM data as little-endian int16 samples
                val pcmBytes = allBytes.copyOfRange(WAV_HEADER_SIZE, allBytes.size)
                val buf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
                val totalSamples = pcmBytes.size / 2
                val samples = ShortArray(totalSamples) { buf.getShort() }

                // Compute sample indices for the 4-second window (clamp to valid range)
                val startSample = ((markedMs - CLIP_HALF_DURATION_MS) * SAMPLE_RATE / 1000L)
                    .toInt().coerceAtLeast(0)
                val endSample = ((markedMs + CLIP_HALF_DURATION_MS) * SAMPLE_RATE / 1000L)
                    .toInt().coerceAtMost(totalSamples)

                if (startSample >= endSample) return@withContext null
                val subClip = samples.copyOfRange(startSample, endSample)

                val outFile = File(
                    file.parentFile,
                    "fn_capture_${System.currentTimeMillis()}.wav",
                )
                if (WavWriter.write(subClip, outFile, SAMPLE_RATE)) outFile.absolutePath else null
            } catch (e: Exception) {
                Log.w(TAG, "extractSubClip failed for path=$wavPath markedMs=$markedMs", e)
                null
            }
        }

    /**
     * Reads the WAV file at [wavPath] and returns [numBars] normalised RMS amplitude values
     * (0.0–1.0) for waveform visualisation. Always runs on [ioDispatcher].
     */
    private suspend fun parseWaveform(wavPath: String, numBars: Int = 120): List<Float> =
        withContext(ioDispatcher) {
            runCatching {
                val bytes = File(wavPath).readBytes()
                if (bytes.size <= WAV_HEADER_SIZE) return@runCatching emptyList<Float>()

                val numSamples = (bytes.size - WAV_HEADER_SIZE) / 2
                if (numSamples < numBars) return@runCatching emptyList<Float>()

                val samplesPerBar = numSamples / numBars
                val rms = FloatArray(numBars)
                var maxRms = 0f

                for (bar in 0 until numBars) {
                    val byteStart = WAV_HEADER_SIZE + bar * samplesPerBar * 2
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
}
