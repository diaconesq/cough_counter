package com.coughcounter.detection

import kotlinx.coroutines.flow.Flow

/**
 * Abstraction over the raw audio source fed into the detection pipeline.
 *
 * The production implementation is [AudioCaptureEngine] (wraps Android [android.media.AudioRecord]).
 * Test implementations (e.g. `FakeAudioCaptureEngine`) can emit controlled synthetic buffers
 * without requiring a real microphone.
 *
 * Each emitted [ShortArray] is a contiguous block of PCM 16-bit signed samples at 16 kHz mono.
 * The buffer length is not constrained by this interface — callers (e.g. [FeatureExtractor])
 * accept arbitrary-length chunks via their internal ring buffer.
 */
interface AudioSource {
    /**
     * Returns a cold [Flow] of raw PCM audio buffers.
     *
     * The flow should remain active until the collecting coroutine is cancelled, at which point
     * all underlying resources (e.g. [android.media.AudioRecord]) must be released.
     *
     * @param audioSource  Android [android.media.MediaRecorder.AudioSource] constant to use.
     *   Defaults to [android.media.MediaRecorder.AudioSource.MIC]. Pass
     *   [android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION] for the A/B test (Opt 8).
     */
    fun audioFlow(
        audioSource: Int = android.media.MediaRecorder.AudioSource.MIC,
    ): Flow<ShortArray>
}
