package com.coughcounter.detection

import com.coughcounter.domain.EventType
import kotlin.math.abs
import kotlin.math.min

/**
 * Frame-level DSP cough detection state machine.
 *
 * Processes a stream of [FrameFeatures] (one per 20 ms hop) and emits a [DetectionEvent] whenever
 * a validated, confidence-scored cough candidate is found. Anti-duplicate suppression (suppression
 * window, merge window) is intentionally **not** applied here; that is delegated to
 * [DetectionCoordinator].
 *
 * The state machine follows dsp-spec.md §12:
 *
 *   IDLE → COLLECTING → VALIDATING → SCORING → (emit event or discard)
 *
 * All thresholds are sourced from thresholds.yaml (inlined as named constants below).
 *
 * @param hopMs  Duration of one hop in milliseconds (default 20 ms from thresholds.yaml).
 */
open class CoughDetector(private val hopMs: Float = 20f) {

    // -----------------------------------------------------------------------
    // Thresholds (thresholds.yaml)
    // -----------------------------------------------------------------------
    private val emaAlpha = 0.01f
    private val minPeakDbAboveFloor = 5.0f          // lowered from 8.0 → 5.0
    private val spectralFluxMin = 0.12f
    private val berMin = 0.25f                       // lowered from 0.35 → 0.25 (throat clear)
    private val zcrMin = 0.05f
    private val zcrMax = 0.25f

    // Event collection
    private val peakSearchWindowFrames = 4   // ceil(80 ms / 20 ms)
    private val endDropDb = 6.0f
    private val decayLimitFrames = 20        // ceil(400 ms / 20 ms)

    // Validation
    private val durationMsMin = 60f          // lowered from 120 → 60 ms (throat clear)
    private val durationMsMax = 700f
    private val onsetRiseMsMax = 150f        // relaxed from 80 → 150 ms (throat clear profile)

    // Confidence scoring
    private val s1Range = 12.0f
    private val s2Range = 0.53f              // ML-calibrated (was 0.38, flux range widened)
    private val s3Range = 0.55f              // maps [0.25, 0.80] → [0, 1]
    private val durCentreMs = 600f           // ML: TP median duration
    private val durHalfMs = 500f             // ML: wider range

    // Accept/reject — per-type, ML-calibrated (thresholds.yaml §thresholds)
    internal var coughAcceptThreshold        = 0.63f  // ML-calibrated (was 0.65); mutable so harness can override
    internal val coughRejectThreshold        = 0.45f
    internal var throatClearAcceptThreshold  = 0.50f  // Softer events need lower bar; mutable so harness can override
    internal val throatClearRejectThreshold  = 0.35f

    // Dual-profile classification (thresholds.yaml §throat_clear_profile)
    private val throatClearOnsetRiseMsMax = 80f   // cough profile boundary for onset
    private val throatClearDurationMsMax = 200f   // short events lean toward throat clear
    private val throatClearBerMax = 0.30f         // softer BER indicates throat clear

    // -----------------------------------------------------------------------
    // Mutable state
    // -----------------------------------------------------------------------
    private var noiseFloorDb: Float? = null   // null until first frame
    private var state: State = State.IDLE

    // Collection state (valid only in COLLECTING)
    private var onsetFrame = 0
    private var peakFrame = 0
    private var peakRmsDb = Float.NEGATIVE_INFINITY
    private val collectedFeatures = mutableListOf<FrameFeatures>()
    private var eventActive = false   // controls EMA suspension

    private enum class State { IDLE, COLLECTING }

    // -----------------------------------------------------------------------
    // Public API
    // -----------------------------------------------------------------------

    /**
     * Process a single analysis frame.
     *
     * EMA ordering (dsp-spec.md §5.1 + §9.2):
     *  - Frame 0: initialise noise floor to rmsDb[0], skip trigger check.
     *  - Subsequent frames in IDLE: update EMA first, then check trigger.
     *  - Trigger frame: EMA update is skipped **after** trigger fires (eventActive=true).
     *  - COLLECTING frames: EMA update suppressed while eventActive=true.
     *
     * @param features  Features extracted from the current frame.
     * @param frameIndex Zero-based frame index used to derive timestamps.
     * @return A [DetectionEvent] when a complete cough is validated and scored; `null` otherwise.
     */
    open fun processFrame(features: FrameFeatures, frameIndex: Int): DetectionEvent? {
        // First frame: initialise noise floor, skip trigger check
        if (noiseFloorDb == null) {
            noiseFloorDb = features.rmsDb
            return null
        }

        val floor = noiseFloorDb!!
        val snrDb = features.rmsDb - floor

        val result = when (state) {
            State.IDLE -> handleIdle(features, snrDb, frameIndex)
            State.COLLECTING -> handleCollecting(features, snrDb, frameIndex, floor)
        }

        // Update EMA after state transition so trigger frame's EMA is suppressed (§9.2)
        if (!eventActive) {
            noiseFloorDb = emaAlpha * features.rmsDb + (1f - emaAlpha) * floor
        }

        return result
    }

    open fun reset() {
        noiseFloorDb = null
        state = State.IDLE
        onsetFrame = 0
        peakFrame = 0
        peakRmsDb = Float.NEGATIVE_INFINITY
        collectedFeatures.clear()
        eventActive = false
    }

    // -----------------------------------------------------------------------
    // State handlers
    // -----------------------------------------------------------------------

    private fun handleIdle(
        features: FrameFeatures,
        snrDb: Float,
        frameIndex: Int,
    ): DetectionEvent? {
        if (isTrigger(snrDb, features)) {
            state = State.COLLECTING
            onsetFrame = frameIndex
            peakFrame = frameIndex
            peakRmsDb = features.rmsDb
            collectedFeatures.clear()
            collectedFeatures.add(features)
            eventActive = true
        }
        return null
    }

    private fun handleCollecting(
        features: FrameFeatures,
        snrDb: Float,
        frameIndex: Int,
        floor: Float,
    ): DetectionEvent? {
        collectedFeatures.add(features)
        val framesFromOnset = frameIndex - onsetFrame

        // --- Peak search (within first peakSearchWindowFrames) ---
        if (framesFromOnset <= peakSearchWindowFrames) {
            if (features.rmsDb > peakRmsDb) {
                peakRmsDb = features.rmsDb
                peakFrame = frameIndex
            }
        }

        // --- End-of-event detection (dsp-spec.md §7.1) ---
        // Once the peak search window completes, the peak is finalized.
        // Per spec, n_end scans from n_peak+1; retroactively check buffered frames
        // to find the earliest decay that may have occurred before the window closed.
        val endThreshold = peakRmsDb - endDropDb
        if (framesFromOnset == peakSearchWindowFrames) {
            val peakIdx = peakFrame - onsetFrame
            for (idx in (peakIdx + 1)..collectedFeatures.lastIndex) {
                if (collectedFeatures[idx].rmsDb <= endThreshold) {
                    return finishEvent(onsetFrame + idx, floor)
                }
            }
        }

        // After peak window: ongoing per-frame decay / timeout detection
        val framesFromPeak = frameIndex - peakFrame
        val decayReached = features.rmsDb <= endThreshold
        val decayTimeout = framesFromPeak >= decayLimitFrames

        val pastPeakWindow = framesFromOnset > peakSearchWindowFrames
        if (pastPeakWindow && (decayReached || decayTimeout)) {
            return finishEvent(frameIndex, floor)
        }

        return null
    }

    // -----------------------------------------------------------------------
    // Event finalization
    // -----------------------------------------------------------------------

    private fun finishEvent(endFrame: Int, floor: Float): DetectionEvent? {
        eventActive = false
        state = State.IDLE

        val onset = onsetFrame
        val peak = peakFrame
        val end = endFrame

        val durationMs = (end - onset) * hopMs
        val onsetRiseMs = (peak - onset) * hopMs
        val peakSnrDb = peakRmsDb - floor

        // Validation rules R1-R5 (dsp-spec.md §7.3)
        if (durationMs < durationMsMin) return null   // R1
        if (durationMs > durationMsMax) return null   // R2
        if (onsetRiseMs > onsetRiseMsMax) return null // R3
        if (end <= peak) return null                  // R4 — no decay
        if (peakSnrDb <= 0f) return null              // R5

        // Derive event metrics over collected frames
        val onsetIndex = 0
        val peakIndex = peak - onset
        val peakFlux = collectedFeatures
            .subList(onsetIndex, min(peakIndex + 1, collectedFeatures.size))
            .maxOf { it.flux }
        val peakBer = collectedFeatures
            .subList(onsetIndex, min(peakIndex + 1, collectedFeatures.size))
            .maxOf { it.ber }

        // Dual-profile classification (thresholds.yaml §throat_clear_profile, §7.4)
        // THROAT_CLEAR: gradual onset (> 80 ms) OR short duration with soft BER
        // Must be determined BEFORE confidence so per-type weights can be applied.
        val type = if (onsetRiseMs > throatClearOnsetRiseMsMax ||
            (durationMs < throatClearDurationMsMax && peakBer < throatClearBerMax)
        ) {
            EventType.THROAT_CLEAR
        } else {
            EventType.COUGH
        }

        // Confidence scoring (dsp-spec.md §8)
        val sPeakDb = ((peakSnrDb - minPeakDbAboveFloor) / s1Range).coerceIn(0f, 1f)
        val sFlux = ((peakFlux - spectralFluxMin) / s2Range).coerceIn(0f, 1f)
        val sBer = ((peakBer - berMin) / s3Range).coerceIn(0f, 1f)
        val sDuration = (1f - abs(durationMs - durCentreMs) / durHalfMs).coerceIn(0f, 1f)
        val confidence = when (type) {
            EventType.COUGH -> {
                // Coughs: high flux is the strongest discriminator (ML: 1.67x separation)
                0.40f * sPeakDb + 0.35f * sFlux + 0.15f * sBer + 0.10f * sDuration
            }
            EventType.THROAT_CLEAR -> {
                // Throat clears: softer onset, lower flux — weight SNR and BER more
                0.35f * sPeakDb + 0.15f * sFlux + 0.30f * sBer + 0.20f * sDuration
            }
        }

        // Zone classification (dsp-spec.md §9.1)
        val zone = when (type) {
            EventType.COUGH -> if (confidence >= coughAcceptThreshold) DetectionZone.ACCEPT else DetectionZone.REVIEW
            EventType.THROAT_CLEAR -> if (confidence >= throatClearAcceptThreshold) DetectionZone.ACCEPT else DetectionZone.REVIEW
        }

        val hopSec = hopMs / 1000f
        return DetectionEvent(
            onsetTimeS = onset * hopSec,
            peakTimeS = peak * hopSec,
            endTimeS = end * hopSec,
            durationMs = durationMs,
            onsetRiseMs = onsetRiseMs,
            peakSnrDb = peakSnrDb,
            peakFlux = peakFlux,
            peakBer = peakBer,
            confidence = confidence,
            zone = zone,
            type = type,
            noiseFloorDb = floor,
            merged = false,
        )
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    /** dsp-spec.md §6 — All four trigger conditions must be satisfied simultaneously. */
    private fun isTrigger(snrDb: Float, f: FrameFeatures): Boolean =
        snrDb >= minPeakDbAboveFloor &&
                f.flux >= spectralFluxMin &&
                f.ber >= berMin &&
                f.zcr in zcrMin..zcrMax
}
