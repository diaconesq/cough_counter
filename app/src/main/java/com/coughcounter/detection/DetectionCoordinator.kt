package com.coughcounter.detection

import android.media.MediaRecorder
import com.coughcounter.domain.EventType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Coordinates the full cough detection pipeline: audio capture → feature extraction →
 * frame-level detection → anti-duplicate post-processing → [DetectionEvent] emission.
 *
 * Anti-duplicate rules (dsp-spec.md §10) applied here:
 *
 *  1. **Suppression window (1 000 ms):** After a cough event is accepted (confidence ≥ 0.55),
 *     any new [DetectionEvent] whose onset falls within 1 000 ms of the previous event's end is
 *     discarded. This prevents echo/reverberation artifacts from being counted twice.
 *
 *  2. **Merge window (800 ms):** If a second event onset falls after the suppression window
 *     but within 800 ms of the last event's end, the two events are merged into one:
 *     onset = min, end = max, confidence = max, merged = true.
 *
 * Suppression takes priority over merge (dsp-spec.md §10.3).
 *
 * @param audioCaptureEngine  Source of raw PCM audio buffers.
 * @param featureExtractor    Converts PCM buffers to per-frame [FrameFeatures].
 * @param coughDetector       Frame-level state machine that emits raw [DetectionEvent] candidates.
 */
class DetectionCoordinator(
    private val audioCaptureEngine: AudioSource,
    private val featureExtractor: FeatureExtractor = FeatureExtractor(),
    private val coughDetector: CoughDetector = CoughDetector(),
) {

    // Anti-duplicate constants (thresholds.yaml: anti_duplicate)
    private val suppressionWindowMs = 1_000f
    private val mergeWindowMs = 800f

    // Accept threshold mirrors for zone re-computation during merge (thresholds.yaml §thresholds)
    private val coughAcceptThreshold get() = coughDetector.coughAcceptThreshold
    private val throatClearAcceptThreshold get() = coughDetector.throatClearAcceptThreshold

    /**
     * Start the detection pipeline and return a cold [Flow] of validated [DetectionEvent]s.
     *
     * The flow is active while the caller's coroutine scope is active. Cancel the scope or the
     * collection job to stop the microphone.
     *
     * Requires [android.Manifest.permission.RECORD_AUDIO].
     *
     * @param audioSource       Android audio source constant (Opt 8 A/B test).
     * @param onBufferProcessed Optional callback invoked after each PCM buffer is processed.
     *   Receives `true` when the buffer was entirely silent (silence gate triggered for all
     *   frames), `false` otherwise. Used by the service for thread-priority management (Opt 7).
     */
    @Suppress("DEPRECATION") // RequiresPermission propagated from AudioCaptureEngine
    fun detectionFlow(
        audioSource: Int = MediaRecorder.AudioSource.MIC,
        onBufferProcessed: ((wasSilent: Boolean) -> Unit)? = null,
    ): Flow<DetectionEvent> = flow {
        var frameIndex = 0
        var lastEvent: DetectionEvent? = null

        featureExtractor.reset()
        coughDetector.reset()

        audioCaptureEngine.audioFlow(audioSource).collect { samples ->
            val frames = featureExtractor.processBuffer(samples)
            onBufferProcessed?.invoke(featureExtractor.lastBufferWasSilent)
            for (features in frames) {
                val candidate = coughDetector.processFrame(features, frameIndex)
                frameIndex++

                if (candidate != null) {
                    val resolved = applyAntiDuplicate(candidate, lastEvent)
                    if (resolved != null) {
                        lastEvent = resolved
                        emit(resolved)
                    } else if (isMergeReplacement(candidate, lastEvent)) {
                        // The candidate caused a merge — update the last emitted event
                        val originalId = lastEvent!!.id
                        lastEvent = mergeEvents(lastEvent!!, candidate)
                        // replacesId set so downstream consumers can discard the prior A emission
                        lastEvent = lastEvent!!.copy(replacesId = originalId)
                        emit(lastEvent!!)
                    }
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Anti-duplicate logic (dsp-spec.md §10)
    // -----------------------------------------------------------------------

    /**
     * Determines whether [candidate] should be emitted, suppressed, or merged with [last].
     *
     * Returns:
     *  - The candidate as-is (emit) when no last event exists or when all windows have elapsed.
     *  - `null` when the candidate falls inside the **suppression window** (discard silently).
     *  - `null` with a side-effect flag when the candidate should trigger a **merge** — use
     *    [isMergeReplacement] to check and [mergeEvents] to build the merged record.
     */
    private fun applyAntiDuplicate(
        candidate: DetectionEvent,
        last: DetectionEvent?,
    ): DetectionEvent? {
        if (last == null) return candidate

        val lastEndMs = last.endTimeS * 1000f
        val candidateOnsetMs = candidate.onsetTimeS * 1000f
        val gapMs = candidateOnsetMs - lastEndMs

        // Suppression window takes priority (§10.3)
        if (gapMs < suppressionWindowMs) return null

        // After suppression window: check merge window
        if (gapMs < suppressionWindowMs + mergeWindowMs) {
            // Signal to caller that a merge should happen (return null to avoid double-emit)
            return null
        }

        return candidate
    }

    /**
     * Returns `true` if [candidate] should be merged with [last] (post-suppression, within
     * merge window). Mirrors the gap check in [applyAntiDuplicate].
     */
    private fun isMergeReplacement(candidate: DetectionEvent, last: DetectionEvent?): Boolean {
        if (last == null) return false
        val lastEndMs = last.endTimeS * 1000f
        val candidateOnsetMs = candidate.onsetTimeS * 1000f
        val gapMs = candidateOnsetMs - lastEndMs
        return gapMs in suppressionWindowMs..(suppressionWindowMs + mergeWindowMs)
    }

    // -----------------------------------------------------------------------
    // Internal test accessors (package-private via `internal`)
    // -----------------------------------------------------------------------

    /** Test accessor for [applyAntiDuplicate]. */
    internal fun applyAntiDuplicateForTest(
        candidate: DetectionEvent,
        last: DetectionEvent?,
    ): DetectionEvent? = applyAntiDuplicate(candidate, last)

    /** Test accessor for [isMergeReplacement]. */
    internal fun isMergeReplacementForTest(
        candidate: DetectionEvent,
        last: DetectionEvent?,
    ): Boolean = isMergeReplacement(candidate, last)

    /** Test accessor for [mergeEvents]. */
    internal fun mergeEventsForTest(a: DetectionEvent, b: DetectionEvent): DetectionEvent =
        mergeEvents(a, b)

    /** dsp-spec.md §10.2 — Merge two adjacent events into one. */
    private fun mergeEvents(a: DetectionEvent, b: DetectionEvent): DetectionEvent {
        val onsetTimeS = minOf(a.onsetTimeS, b.onsetTimeS)
        val endTimeS = maxOf(a.endTimeS, b.endTimeS)
        val confidence = maxOf(a.confidence, b.confidence)
        // Inherit type from whichever event has higher confidence
        val type = if (a.confidence >= b.confidence) a.type else b.type
        val zone = when (type) {
            EventType.COUGH -> if (confidence >= coughAcceptThreshold) DetectionZone.ACCEPT else DetectionZone.REVIEW
            EventType.THROAT_CLEAR -> if (confidence >= throatClearAcceptThreshold) DetectionZone.ACCEPT else DetectionZone.REVIEW
        }
        val durationMs = (endTimeS - onsetTimeS) * 1000f
        val peakTimeS = if (a.confidence >= b.confidence) a.peakTimeS else b.peakTimeS
        return DetectionEvent(
            onsetTimeS = onsetTimeS,
            peakTimeS = peakTimeS,
            endTimeS = endTimeS,
            durationMs = durationMs,
            onsetRiseMs = (peakTimeS - onsetTimeS) * 1000f,
            peakSnrDb = maxOf(a.peakSnrDb, b.peakSnrDb),
            peakFlux = maxOf(a.peakFlux, b.peakFlux),
            peakBer = maxOf(a.peakBer, b.peakBer),
            confidence = confidence,
            zone = zone,
            type = type,
            noiseFloorDb = a.noiseFloorDb,
            merged = true,
        )
    }
}
