package com.coughcounter.validation

import com.coughcounter.domain.EventType

/**
 * Per-event-type detection accuracy metrics derived from a ground-truth comparison.
 *
 * @property tp True positives: detections that matched an annotation within tolerance.
 * @property fp False positives: detections that did not match any annotation.
 * @property fn False negatives: annotations that were not matched by any detection.
 */
data class TypeMetrics(val tp: Int, val fp: Int, val fn: Int) {
    /** Precision = TP / (TP + FP). Returns 1.0 when there are no detections (vacuously precise). */
    val precision: Double
        get() = if (tp + fp == 0) 1.0 else tp.toDouble() / (tp + fp)

    /** Recall = TP / (TP + FN). Returns 1.0 when there are no annotations (vacuously complete). */
    val recall: Double
        get() = if (tp + fn == 0) 1.0 else tp.toDouble() / (tp + fn)

    /** F1 = harmonic mean of precision and recall. Returns 0.0 when both are 0. */
    val f1: Double
        get() = if (precision + recall == 0.0) 0.0 else 2 * precision * recall / (precision + recall)
}

/**
 * Latency statistics over all true-positive matches.
 *
 * Latency is defined as `detection_onset_ms − annotation_timestamp_ms` (signed).
 *
 * @property p50Ms  50th-percentile latency in milliseconds.
 * @property p95Ms  95th-percentile latency in milliseconds.
 * @property maxMs  Maximum (absolute) latency in milliseconds.
 * @property samples  Number of TP pairs contributing to these stats.
 */
data class LatencyStats(
    val p50Ms: Double,
    val p95Ms: Double,
    val maxMs: Double,
    val samples: Int,
)

/**
 * Full evaluation report produced by [DetectionHarness] for one recording.
 *
 * @property recordingFile    Name of the recording file evaluated (or "<synthetic>" for injected frames).
 * @property totalAnnotations Total number of ground-truth annotations.
 * @property totalDetections  Total number of deduplicated detections produced by the pipeline.
 * @property byType           Per-[EventType] breakdown of TP/FP/FN.
 * @property overall          Aggregate TP/FP/FN across all event types.
 * @property latencyStats     Latency percentiles for TP matches only.
 * @property passesThresholds True when precision ≥ [HarnessConfig.minPrecision] AND
 *                            recall ≥ [HarnessConfig.minRecall].
 */
data class HarnessReport(
    val recordingFile: String,
    val totalAnnotations: Int,
    val totalDetections: Int,
    val byType: Map<EventType, TypeMetrics>,
    val overall: TypeMetrics,
    val latencyStats: LatencyStats,
    val passesThresholds: Boolean,
) {
    /** Returns a human-readable multi-line summary of this report. */
    fun summary(): String = buildString {
        appendLine("=== Detection Validation Report ===")
        appendLine("Recording   : $recordingFile")
        appendLine("Annotations : $totalAnnotations")
        appendLine("Detections  : $totalDetections")
        appendLine()
        appendLine("--- Per-Type Metrics ---")
        byType.forEach { (type, m) ->
            appendLine(
                "%-15s  TP=%-3d FP=%-3d FN=%-3d  P=%.3f  R=%.3f  F1=%.3f".format(
                    type.name, m.tp, m.fp, m.fn, m.precision, m.recall, m.f1
                )
            )
        }
        appendLine()
        appendLine("--- Overall Metrics ---")
        with(overall) {
            appendLine("TP=%-3d FP=%-3d FN=%-3d  Precision=%.3f  Recall=%.3f  F1=%.3f".format(
                tp, fp, fn, precision, recall, f1
            ))
        }
        appendLine()
        appendLine("--- Latency Stats (TP matches only, signed onset-to-annotation) ---")
        with(latencyStats) {
            appendLine("Samples=%-4d  P50=%+.1fms  P95=%+.1fms  Max=%+.1fms".format(
                samples, p50Ms, p95Ms, maxMs
            ))
        }
        appendLine()
        appendLine("PASSES THRESHOLDS: $passesThresholds")
    }
}

/**
 * Cross-recording aggregate report produced by [DetectionHarness.aggregateReports].
 *
 * Precision/recall/F1 are recomputed from the summed TP/FP/FN totals across all recordings,
 * not averaged per-recording.
 *
 * @property byType         Summed [TypeMetrics] per [EventType] across all recordings.
 * @property overall        Summed overall [TypeMetrics] across all recordings.
 * @property recordingCount Total number of recordings included.
 * @property passCount      Number of recordings that passed thresholds.
 * @property failCount      Number of recordings that failed thresholds.
 */
data class AggregateReport(
    val byType: Map<EventType, TypeMetrics>,
    val overall: TypeMetrics,
    val recordingCount: Int,
    val passCount: Int,
    val failCount: Int,
) {
    /** Returns a human-readable multi-line summary of the aggregate results. */
    fun summary(): String = buildString {
        appendLine("=== Aggregate Validation Report (${recordingCount} recording(s)) ===")
        appendLine("Passed: $passCount  Failed: $failCount")
        appendLine()
        appendLine("--- Per-Type Metrics (summed TP/FP/FN) ---")
        byType.forEach { (type, m) ->
            appendLine(
                "%-15s  TP=%-3d FP=%-3d FN=%-3d  P=%.3f  R=%.3f  F1=%.3f".format(
                    type.name, m.tp, m.fp, m.fn, m.precision, m.recall, m.f1
                )
            )
        }
        appendLine()
        appendLine("--- Overall ---")
        with(overall) {
            appendLine("TP=%-3d FP=%-3d FN=%-3d  Precision=%.3f  Recall=%.3f  F1=%.3f".format(
                tp, fp, fn, precision, recall, f1
            ))
        }
    }
}
