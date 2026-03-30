package com.coughcounter.monitoring

import com.coughcounter.detection.AudioSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach

/**
 * Thread-safe circular (ring) buffer for PCM audio samples.
 *
 * Capacity is fixed at construction time. When the buffer is full, older samples are overwritten.
 * Writes are expected on the audio IO thread; reads happen on coroutine threads. Both operations
 * are synchronized on the same monitor for correctness — brief contention is acceptable because
 * reads are rare (at most one per detection event).
 *
 * @param capacitySamples Total sample capacity. For a 30-second window at 16 kHz: 480 000.
 */
class PcmRingBuffer(val capacitySamples: Int) {

    private val buffer = ShortArray(capacitySamples)

    /** Index of the slot where the *next* write will land. */
    private var writePos = 0

    /** Number of valid samples currently in the buffer (capped at [capacitySamples]). */
    private var count = 0

    /**
     * Writes [length] samples from [samples] (starting at [offset]) into the circular buffer.
     * Overwrites the oldest samples when capacity is exceeded.
     */
    @Synchronized
    fun write(samples: ShortArray, offset: Int = 0, length: Int = samples.size) {
        val actual = minOf(length, samples.size - offset)
        for (i in 0 until actual) {
            buffer[writePos] = samples[offset + i]
            writePos = (writePos + 1) % capacitySamples
        }
        count = minOf(count + actual, capacitySamples)
    }

    /**
     * Returns the last [numSamples] samples in chronological order (oldest → newest).
     * If fewer than [numSamples] have been written, returns all available samples.
     */
    @Synchronized
    fun readLast(numSamples: Int): ShortArray {
        val n = minOf(numSamples, count)
        val result = ShortArray(n)
        var readPos = Math.floorMod(writePos - n, capacitySamples)
        for (i in 0 until n) {
            result[i] = buffer[readPos]
            readPos = (readPos + 1) % capacitySamples
        }
        return result
    }
}

/**
 * Wraps an [AudioSource] to tee every emitted buffer into a [PcmRingBuffer] before forwarding
 * it to the downstream detection pipeline.
 *
 * Ring-buffer writes happen on the same audio IO thread as the microphone capture — no new
 * threads are created and no additional copy is made (the buffer already owns its data).
 */
internal class RingBufferTapAudioSource(
    private val delegate: AudioSource,
    private val ringBuffer: PcmRingBuffer,
) : AudioSource {
    override fun audioFlow(audioSource: Int): Flow<ShortArray> =
        delegate.audioFlow(audioSource).onEach { samples -> ringBuffer.write(samples) }
}
