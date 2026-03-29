package com.coughcounter.detection

import com.coughcounter.domain.EventType
import java.util.UUID

/**
 * Zone classification for a detected cough event, derived from the confidence score.
 *
 * Per dsp-spec.md §9.1 and thresholds.yaml:
 *  - [ACCEPT]  confidence >= 0.65
 *  - [REVIEW]  0.45 <= confidence < 0.65
 */
enum class DetectionZone {
    /** High-confidence detection: confidence >= 0.65. */
    ACCEPT,

    /** Low-confidence detection: 0.45 <= confidence < 0.65. Emitted but flagged. */
    REVIEW,
}

/**
 * Output record produced by the DSP detection pipeline for each accepted or reviewed cough event.
 *
 * This is the **pipeline output type**. It is intentionally separate from the Room database entity
 * [com.coughcounter.data.model.CoughEvent] to decouple the DSP layer from the persistence layer.
 *
 * All time values are expressed as floating-point seconds relative to the start of the audio
 * stream. Field semantics match dsp-spec.md §11 exactly.
 *
 * @property onsetTimeS   Absolute time (s) of the onset frame (trigger frame).
 * @property peakTimeS    Absolute time (s) of the frame with maximum RMS within the event.
 * @property endTimeS     Absolute time (s) of the end-of-event frame.
 * @property durationMs   Event duration in milliseconds (endTimeS − onsetTimeS) * 1000.
 * @property onsetRiseMs  Rise time in ms from onset to peak RMS frame.
 * @property peakSnrDb    Peak RMS level in dB above the adaptive noise floor.
 * @property peakFlux     Maximum half-wave-rectified spectral flux within the event.
 * @property peakBer      Maximum 500–2000 Hz band-energy ratio within the event.
 * @property confidence   Weighted confidence score in [0.0, 1.0].
 * @property zone         Whether this event is in the ACCEPT or REVIEW zone.
 * @property type         Whether this event is a [EventType.COUGH] or [EventType.THROAT_CLEAR].
 * @property noiseFloorDb Adaptive noise floor value (dBFS) at the time of the onset frame.
 * @property merged       True when this event is the result of merging two adjacent events.
 * @property id           Unique identifier for this emission; stable across `.copy()` calls.
 * @property replacesId   Non-null when this event supersedes a prior emission with this id.
 */
data class DetectionEvent(
    val onsetTimeS: Float,
    val peakTimeS: Float,
    val endTimeS: Float,
    val durationMs: Float,
    val onsetRiseMs: Float,
    val peakSnrDb: Float,
    val peakFlux: Float,
    val peakBer: Float,
    val confidence: Float,
    val zone: DetectionZone,
    val type: EventType,
    val noiseFloorDb: Float,
    val merged: Boolean = false,
    val id: String = UUID.randomUUID().toString(),
    val replacesId: String? = null,
)
