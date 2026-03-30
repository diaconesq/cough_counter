package com.coughcounter.detection

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

// ---------------------------------------------------------------------------
// Frame-level feature record
// ---------------------------------------------------------------------------

/**
 * DSP features extracted from a single 20 ms analysis frame (after Hann windowing).
 * Produced by [FeatureExtractor.processBuffer] for every hop position.
 *
 * @property rmsDb  RMS energy converted to dBFS; computed on windowed samples.
 * @property zcr    Zero-crossing rate per sample; computed on **raw** (unwindowed) samples.
 * @property flux   Half-wave-rectified spectral flux normalised to [0, 1] range (129 bins).
 * @property ber    Band-energy ratio for the 500–2000 Hz band.
 */
data class FrameFeatures(
    val rmsDb: Float,
    val zcr: Float,
    val flux: Float,
    val ber: Float,
)

// ---------------------------------------------------------------------------
// FeatureExtractor
// ---------------------------------------------------------------------------

/**
 * Stateful frame-level DSP feature extractor for the cough detection pipeline.
 *
 * Maintains an internal ring buffer so callers may feed arbitrary-length PCM chunks obtained
 * from [AudioCaptureEngine]. For each full 160-sample frame it computes [FrameFeatures] using
 * the algorithms defined in dsp-spec.md §4.
 *
 * Parameters are read from thresholds.yaml (inlined as compile-time constants):
 *   - frame_length = 160 samples (20 ms @ 8 kHz)
 *   - hop_length   = 160 samples (20 ms @ 8 kHz)
 *   - n_fft        = 256
 *   - sample_norm  = 32 768.0
 */
class FeatureExtractor {

    // Framing constants (thresholds.yaml: framing / fft)
    private val frameLength = 160
    private val hopLength = 160
    private val nFft = 256
    private val nBins = 129          // n_fft/2 + 1
    private val bandLowBin = 16      // round(500 / 31.25)  — unchanged: 8000/256 = 31.25 Hz/bin
    private val bandHighBin = 64     // round(2000 / 31.25) — unchanged
    private val sampleNorm = 32768f
    private val rmsFloor = 1e-9f
    private val energyEpsilon = 1e-12f

    /**
     * RMS amplitude below which a frame is treated as silence; FFT is skipped. ~-36 dBFS.
     * Optimisation 1: silence gate avoids expensive FFT computation for quiet frames.
     */
    private val silenceRmsThreshold = 0.018f

    /**
     * Exposed for callers to check whether ALL frames in the most recent [processBuffer] call
     * were silent (i.e. the FFT was skipped for every frame in that buffer).
     * Used by [com.coughcounter.monitoring.MonitoringForegroundService] to lower thread priority
     * after a sustained silence (Optimisation 7).
     */
    var lastBufferWasSilent: Boolean = false
        private set

    // Hann window, precomputed once
    private val hannWindow: FloatArray = FloatArray(frameLength) { i ->
        (0.5f * (1f - cos(2.0 * PI * i / (frameLength - 1)))).toFloat()
    }

    // Ring buffer: holds enough samples for one full frame behind the read head
    private val ringBuffer = FloatArray(frameLength + hopLength)
    private var bufferedSamples = 0

    // Previous one-sided magnitude spectrum (for spectral flux)
    private var prevSpectrum = FloatArray(nBins) { 0f }

    /**
     * Feed raw PCM samples (int16, 8 kHz mono) into the extractor.
     *
     * Returns one [FrameFeatures] per complete hop. For an input of N samples this produces
     * `floor((N + buffered) / hopLength)` features, capped by available full frames.
     *
     * Optimisation 1 (silence gate): when a frame's RMS is below [silenceRmsThreshold] the
     * expensive Hann windowing + FFT is skipped and a zero-valued [FrameFeatures] is returned
     * for that frame instead.  Ring-buffer state is still advanced correctly.
     *
     * @param rawPcm  Raw 16-bit PCM samples from AudioRecord.
     */
    fun processBuffer(rawPcm: ShortArray): List<FrameFeatures> {
        val result = mutableListOf<FrameFeatures>()

        // Normalise and append to ring buffer, expanding if needed
        val combined = FloatArray(bufferedSamples + rawPcm.size)
        for (i in 0 until bufferedSamples) combined[i] = ringBuffer[i]
        for (i in rawPcm.indices) combined[bufferedSamples + i] = rawPcm[i] / sampleNorm

        var pos = 0
        var allSilent = true
        while (pos + frameLength <= combined.size) {
            // Opt 1 — quick RMS check: skip FFT for silent frames
            var sumSq = 0f
            for (i in pos until pos + frameLength) {
                val s = combined[i]
                sumSq += s * s
            }
            val frameRms = sqrt(sumSq / frameLength)

            if (frameRms < silenceRmsThreshold) {
                // Silent frame: emit cheap FrameFeatures, advance buffer position, skip FFT
                val rmsDb = if (frameRms > rmsFloor) (20f * log10(frameRms)) else -96f
                result.add(FrameFeatures(rmsDb = rmsDb, zcr = 0f, flux = 0f, ber = 0f))
                pos += hopLength
                continue
            }

            allSilent = false
            val raw = combined.copyOfRange(pos, pos + frameLength)
            result.add(extractFrame(raw))
            pos += hopLength
        }

        // Update silence flag: true only when at least one frame was processed and all were silent
        lastBufferWasSilent = allSilent && result.isNotEmpty()

        // Keep remaining samples in ring buffer
        val remaining = combined.size - pos
        bufferedSamples = remaining
        if (remaining > 0) combined.copyInto(ringBuffer, 0, pos, pos + remaining)

        return result
    }

    /** Reset internal state (ring buffer, previous spectrum). */
    fun reset() {
        ringBuffer.fill(0f)
        bufferedSamples = 0
        prevSpectrum = FloatArray(nBins) { 0f }
        lastBufferWasSilent = false
    }

    // ---------------------------------------------------------------------------
    // Frame-level computations (dsp-spec.md §4)
    // ---------------------------------------------------------------------------

    private fun extractFrame(raw: FloatArray): FrameFeatures {
        // Apply Hann window
        val windowed = FloatArray(frameLength) { i -> raw[i] * hannWindow[i] }

        val rmsDb = computeRmsDb(windowed)
        val zcr = computeZcr(raw)
        val spectrum = computeMagnitudeSpectrum(windowed)
        val flux = computeSpectralFlux(spectrum)
        val ber = computeBer(spectrum)

        prevSpectrum = spectrum
        return FrameFeatures(rmsDb = rmsDb, zcr = zcr, flux = flux, ber = ber)
    }

    /** dsp-spec.md §4.1 — RMS energy in dBFS on windowed samples. */
    private fun computeRmsDb(windowed: FloatArray): Float {
        val rms = sqrt(windowed.map { it * it }.average().toFloat())
        return 20f * log10(max(rms, rmsFloor))
    }

    /** dsp-spec.md §4.2 — Zero-crossing rate per sample on **raw** (unwindowed) frame. */
    private fun computeZcr(raw: FloatArray): Float {
        var crossings = 0
        for (i in 1 until raw.size) {
            val sA = if (raw[i - 1] >= 0f) 1 else -1
            val sB = if (raw[i] >= 0f) 1 else -1
            if (sA != sB) crossings++
        }
        return crossings.toFloat() / frameLength
    }

    /** dsp-spec.md §4.3 — Half-wave-rectified spectral flux normalised by bin count. */
    private fun computeSpectralFlux(spectrum: FloatArray): Float {
        var sum = 0f
        for (i in 0 until nBins) {
            val diff = spectrum[i] - prevSpectrum[i]
            if (diff > 0f) sum += diff
        }
        return sum / nBins
    }

    /** dsp-spec.md §4.4 — Band-energy ratio for 500–2000 Hz bins [16..64]. */
    private fun computeBer(spectrum: FloatArray): Float {
        var bandEnergy = 0f
        var totalEnergy = 0f
        for (i in 0 until nBins) {
            val sq = spectrum[i] * spectrum[i]
            totalEnergy += sq
            if (i in bandLowBin..bandHighBin) bandEnergy += sq
        }
        return bandEnergy / (totalEnergy + energyEpsilon)
    }

    /**
     * Compute the one-sided magnitude spectrum via a radix-2 Cooley-Tukey FFT.
     * Input is Hann-windowed frame (320 samples), zero-padded to [nFft] = 512.
     */
    private fun computeMagnitudeSpectrum(windowed: FloatArray): FloatArray {
        val re = FloatArray(nFft)
        val im = FloatArray(nFft)
        windowed.copyInto(re, 0, 0, minOf(windowed.size, nFft))

        fftInPlace(re, im)

        return FloatArray(nBins) { i -> sqrt(re[i] * re[i] + im[i] * im[i]) }
    }

    /** In-place iterative radix-2 DIT FFT. Operates on power-of-2 arrays. */
    private fun fftInPlace(re: FloatArray, im: FloatArray) {
        val n = re.size
        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = n ushr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit ushr 1
            }
            j = j xor bit
            if (i < j) {
                var tmp = re[i]; re[i] = re[j]; re[j] = tmp
                tmp = im[i]; im[i] = im[j]; im[j] = tmp
            }
        }
        // Butterfly stages
        var len = 2
        while (len <= n) {
            val halfLen = len ushr 1
            val ang = -PI / halfLen
            val wBaseRe = cos(ang).toFloat()
            val wBaseIm = sin(ang).toFloat()
            var start = 0
            while (start < n) {
                var uRe = 1f
                var uIm = 0f
                for (k in 0 until halfLen) {
                    val eRe = re[start + k]
                    val eIm = im[start + k]
                    val oRe = re[start + k + halfLen] * uRe - im[start + k + halfLen] * uIm
                    val oIm = re[start + k + halfLen] * uIm + im[start + k + halfLen] * uRe
                    re[start + k] = eRe + oRe
                    im[start + k] = eIm + oIm
                    re[start + k + halfLen] = eRe - oRe
                    im[start + k + halfLen] = eIm - oIm
                    val newURe = uRe * wBaseRe - uIm * wBaseIm
                    uIm = uRe * wBaseIm + uIm * wBaseRe
                    uRe = newURe
                }
                start += len
            }
            len = len shl 1
        }
    }
}
