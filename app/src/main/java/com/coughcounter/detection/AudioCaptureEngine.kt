package com.coughcounter.detection

import android.Manifest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.annotation.RequiresPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive

/**
 * Wraps Android's [AudioRecord] to produce a continuous [Flow] of raw PCM audio buffers.
 *
 * Audio format (thresholds.yaml: framing):
 *  - Sample rate:  8 000 Hz
 *  - Channel:      MONO
 *  - Encoding:     PCM 16-bit signed
 *  - Buffer size:  at least 2× the minimum required by the platform
 *
 * Each emitted [ShortArray] contains exactly [readBufferSamples] samples (approximately 20 ms
 * at 8 kHz, aligned to the hop length so the [FeatureExtractor] ring buffer stays consistent).
 *
 * The flow completes when the coroutine that collects it is cancelled; [AudioRecord] is released
 * automatically via a finally block.
 *
 * Usage:
 * ```kotlin
 * audioCaptureEngine.audioFlow()
 *     .collect { samples -> featureExtractor.processBuffer(samples) }
 * ```
 *
 * Callers must hold [Manifest.permission.RECORD_AUDIO]; the annotation surfaces this requirement
 * at the call site.
 */
class AudioCaptureEngine : AudioSource {

    // Audio constants (thresholds.yaml: framing)
    private val sampleRate = 8_000
    private val channelConfig = AudioFormat.CHANNEL_IN_MONO
    private val audioEncoding = AudioFormat.ENCODING_PCM_16BIT

    /**
     * Number of samples per read. 160 samples = 20 ms at 8 kHz, matching one DSP frame length.
     * Using the frame length ensures the extractor always processes at least one full frame.
     */
    private val readBufferSamples = 160   // frame_length_samples

    /**
     * Returns a cold [Flow] that continuously emits [ShortArray] buffers from the microphone.
     *
     * The flow runs on [Dispatchers.IO] internally. Collect it from a coroutine scope whose
     * lifetime matches the desired monitoring session.
     *
     * @throws SecurityException if [Manifest.permission.RECORD_AUDIO] is not granted.
     */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override fun audioFlow(audioSource: Int): Flow<ShortArray> = flow {
        val minBufferBytes = AudioRecord.getMinBufferSize(
            sampleRate,
            channelConfig,
            audioEncoding,
        )
        // Use at least 2× minimum to reduce under-run risk
        val bufferBytes = maxOf(minBufferBytes * 2, readBufferSamples * Short.SIZE_BYTES * 4)

        val recorder = AudioRecord(
            audioSource,
            sampleRate,
            channelConfig,
            audioEncoding,
            bufferBytes,
        )

        check(recorder.state == AudioRecord.STATE_INITIALIZED) {
            "AudioRecord failed to initialise (state=${recorder.state})"
        }

        try {
            recorder.startRecording()
            val buffer = ShortArray(readBufferSamples)
            while (currentCoroutineContext().isActive) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read > 0) {
                    // Safe: FeatureExtractor.processBuffer copies all samples immediately;
                    // the buffer is not held beyond the collect call.
                    emit(buffer)
                }
            }
        } finally {
            recorder.stop()
            recorder.release()
        }
    }.flowOn(Dispatchers.IO)
}
