package com.coughcounter.monitoring

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class NoiseSuppressionTest {

    // ── Replicated suppression logic (must match MonitoringForegroundService) ──
    private val NOISE_WINDOW_SIZE = 150
    private val TRIGGER_FRACTION = 0.60f
    private val RECOVER_FRACTION = 0.30f
    private val MIN_FRAMES = 50

    private fun runNoiseWindow(wasSilentSequence: List<Boolean>): List<Boolean> {
        val window = ArrayDeque<Boolean>(NOISE_WINDOW_SIZE)
        val isNoisy = AtomicBoolean(false)
        val noisyHistory = mutableListOf<Boolean>()
        for (wasSilent in wasSilentSequence) {
            if (window.size >= NOISE_WINDOW_SIZE) window.removeFirst()
            window.addLast(!wasSilent)
            if (window.size >= MIN_FRAMES) {
                val fraction = window.count { it }.toFloat() / window.size
                val shouldBeNoisy = if (isNoisy.get()) {
                    fraction > RECOVER_FRACTION
                } else {
                    fraction > TRIGGER_FRACTION
                }
                isNoisy.set(shouldBeNoisy)
            }
            noisyHistory.add(isNoisy.get())
        }
        return noisyHistory
    }

    private fun silentBuffer() = true   // wasSilent=true
    private fun noisyBuffer() = false   // wasSilent=false (sound present)

    @Test
    fun `sustained noise triggers suppression within 3 seconds`() {
        // 150 noisy frames = 3 seconds of continuous noise → should suppress
        val input = List(150) { noisyBuffer() }
        val result = runNoiseWindow(input)
        assertTrue("Suppression should trigger after 3s of noise", result.last())
    }

    @Test
    fun `brief noise does not trigger suppression`() {
        // 25 noisy frames (< 60% of the first 50-frame window) → should NOT suppress.
        // At MIN_FRAMES (frame 50): window = [25 noisy + 25 silent] → 50% < 60% threshold.
        val input = List(25) { noisyBuffer() } + List(125) { silentBuffer() }
        val result = runNoiseWindow(input)
        assertFalse("Brief noise (25 frames) is below trigger threshold, should not suppress", result.last())
    }

    @Test
    fun `suppression recovers when environment quiets`() {
        // 3s noise → suppressed, then 3s silence → should recover
        val noise = List(150) { noisyBuffer() }
        val silence = List(150) { silentBuffer() }
        val result = runNoiseWindow(noise + silence)
        assertTrue("Should be suppressed after noise phase", result[149])
        assertFalse("Should recover after sustained silence", result.last())
    }

    @Test
    fun `intermittent noise below threshold does not suppress`() {
        // Alternating noisy/silent (50% non-silent) → below 60% threshold → no suppression
        val input = List(150) { i -> i % 2 == 0 }  // alternating true/false (wasSilent)
        val result = runNoiseWindow(input)
        assertFalse("50% noise is below trigger threshold, should not suppress", result.last())
    }

    @Test
    fun `hysteresis keeps suppression on during partial recovery`() {
        // After triggering, noise drops to 40% (above recover threshold 30%)
        // → should STAY suppressed (hysteresis)
        val loudNoise = List(150) { noisyBuffer() }  // trigger suppression
        // 40% noise: 2 noisy + 3 silent repeating
        val partialNoise = List(150) { i -> i % 5 >= 2 }  // 3/5 = 60% wasSilent → 40% non-silent
        val result = runNoiseWindow(loudNoise + partialNoise)
        assertTrue("Should be suppressed after noise phase", result[149])
        assertTrue("Hysteresis: 40% noise is above recover threshold, should STAY suppressed", result.last())
    }

    @Test
    fun `stitched fp scenario triggers suppression`() {
        // Simulates stitched FP recording: 10 bursts of 10 noisy frames, 5 silent between
        // Total non-silent: 100/150 = 66.7% → above trigger
        val input = buildList {
            repeat(10) {
                repeat(10) { add(noisyBuffer()) }
                repeat(5) { add(silentBuffer()) }
            }
        }
        val result = runNoiseWindow(input)
        assertTrue("Clustered FP scenario should trigger suppression", result.last())
    }
}
