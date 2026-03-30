package com.coughcounter.integration

import com.coughcounter.detection.AudioSource
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * Test double for [com.coughcounter.detection.AudioCaptureEngine].
 *
 * Implements [AudioSource] so it can be passed directly to [com.coughcounter.detection.DetectionCoordinator].
 *
 * Usage in tests:
 * ```kotlin
 * val fake = FakeAudioCaptureEngine()
 * val coordinator = DetectionCoordinator(fake, FeatureExtractor(), fakeCoughDetector)
 *
 * // Push a buffer to trigger processFrame calls:
 * fake.pushBuffer(ShortArray(320))
 *
 * // Close to complete the flow when done:
 * fake.close()
 * ```
 *
 * Each [pushBuffer] enqueues a [ShortArray] into an unlimited channel.  The [audioFlow]
 * will emit buffers in order as the coordinator collects them.
 *
 * 320 samples = one 20 ms DSP frame at 16 kHz; [com.coughcounter.detection.FeatureExtractor]
 * produces **2** [com.coughcounter.detection.FrameFeatures] per 320-sample buffer (frame 0 at
 * offset 0, frame 1 at offset 160 samples / 10 ms hop), so [pushBuffer] causes two
 * [com.coughcounter.detection.CoughDetector.processFrame] invocations.
 */
class FakeAudioCaptureEngine : AudioSource {

    private val channel = Channel<ShortArray>(Channel.UNLIMITED)

    /**
     * Enqueue [buffer] for consumption by the coordinator's [audioFlow] collector.
     * A 320-sample zero-filled buffer is used by default; the actual sample values do not
     * matter because [FakeCoughDetector] ignores [com.coughcounter.detection.FrameFeatures].
     */
    fun pushBuffer(buffer: ShortArray = ShortArray(320)) {
        channel.trySend(buffer)
    }

    /**
     * Close the underlying channel, which terminates the [audioFlow] cold flow and signals
     * normal completion to the coordinator.
     */
    fun close() {
        channel.close()
    }

    override fun audioFlow(audioSource: Int): Flow<ShortArray> = channel.receiveAsFlow()
}
