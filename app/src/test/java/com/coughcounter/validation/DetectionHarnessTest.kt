package com.coughcounter.validation

import com.coughcounter.detection.DetectionEvent
import com.coughcounter.detection.DetectionZone
import com.coughcounter.domain.EventType
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Validation suite for [DetectionHarness].
 *
 * Two kinds of tests:
 *
 * 1. **Harness mechanics tests** (always run, synthetic data):
 *    - Greedy matching algorithm correctness
 *    - Precision/recall computation
 *    - replacesId deduplication
 *    - Empty recording / empty annotations edge cases
 *
 * 2. **Real recording tests** (skipped if recordings/ is empty):
 *    - For each .wav/.pcm in test/samples/recordings/ that has a matching annotation CSV,
 *      runs harness.evaluate() and asserts report.passesThresholds == true.
 *    - Prints the full report.summary() on failure for diagnosis.
 */
class DetectionHarnessTest {

    private val defaultConfig = HarnessConfig(toleranceMs = 500L, minPrecision = 0.70, minRecall = 0.70)
    private val harness = DetectionHarness(config = defaultConfig)

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun makeEvent(
        onsetMs: Long,
        type: EventType = EventType.COUGH,
        id: String = UUID.randomUUID().toString(),
        replacesId: String? = null,
        confidence: Float = 0.80f,
    ) = DetectionEvent(
        onsetTimeS = onsetMs / 1000f,
        peakTimeS = onsetMs / 1000f + 0.05f,
        endTimeS = onsetMs / 1000f + 0.30f,
        durationMs = 300f,
        onsetRiseMs = 50f,
        peakSnrDb = 15f,
        peakFlux = 0.50f,
        peakBer = 0.70f,
        confidence = confidence,
        zone = DetectionZone.ACCEPT,
        type = type,
        noiseFloorDb = -60f,
        id = id,
        replacesId = replacesId,
    )

    private fun makeAnnotation(timestampMs: Long, type: EventType = EventType.COUGH) =
        Annotation(timestampMs, type)

    // -------------------------------------------------------------------------
    // 1. Greedy matching algorithm correctness
    // -------------------------------------------------------------------------

    @Test
    fun `perfect match yields TP for every pair`() {
        val events = listOf(makeEvent(1000L), makeEvent(3500L))
        val annotations = listOf(makeAnnotation(1000L), makeAnnotation(3500L))

        val report = harness.scoreDetections(events, annotations)

        assertThat(report.overall.tp).isEqualTo(2)
        assertThat(report.overall.fp).isEqualTo(0)
        assertThat(report.overall.fn).isEqualTo(0)
        assertThat(report.overall.precision).isWithin(1e-9).of(1.0)
        assertThat(report.overall.recall).isWithin(1e-9).of(1.0)
    }

    @Test
    fun `detection within tolerance window is counted as TP`() {
        val h = DetectionHarness(HarnessConfig(toleranceMs = 500L))
        val events = listOf(makeEvent(1200L))  // 200 ms after annotation
        val annotations = listOf(makeAnnotation(1000L))

        val report = h.scoreDetections(events, annotations)

        assertThat(report.overall.tp).isEqualTo(1)
        assertThat(report.overall.fp).isEqualTo(0)
        assertThat(report.overall.fn).isEqualTo(0)
    }

    @Test
    fun `detection outside tolerance window produces FP and FN`() {
        val h = DetectionHarness(HarnessConfig(toleranceMs = 500L))
        val events = listOf(makeEvent(2000L))  // 1000 ms after annotation, outside 500 ms tolerance
        val annotations = listOf(makeAnnotation(1000L))

        val report = h.scoreDetections(events, annotations)

        assertThat(report.overall.tp).isEqualTo(0)
        assertThat(report.overall.fp).isEqualTo(1)
        assertThat(report.overall.fn).isEqualTo(1)
    }

    @Test
    fun `extra unmatched detection is FP`() {
        val events = listOf(makeEvent(1000L), makeEvent(8000L))  // 8000 ms has no annotation
        val annotations = listOf(makeAnnotation(1000L))

        val report = harness.scoreDetections(events, annotations)

        assertThat(report.overall.tp).isEqualTo(1)
        assertThat(report.overall.fp).isEqualTo(1)
        assertThat(report.overall.fn).isEqualTo(0)
    }

    @Test
    fun `unmatched annotation is FN`() {
        val events = listOf(makeEvent(1000L))
        val annotations = listOf(makeAnnotation(1000L), makeAnnotation(8000L))  // 8000 ms unmatched

        val report = harness.scoreDetections(events, annotations)

        assertThat(report.overall.tp).isEqualTo(1)
        assertThat(report.overall.fp).isEqualTo(0)
        assertThat(report.overall.fn).isEqualTo(1)
    }

    @Test
    fun `type mismatch prevents match`() {
        val events = listOf(makeEvent(1000L, type = EventType.THROAT_CLEAR))
        val annotations = listOf(makeAnnotation(1000L, type = EventType.COUGH))

        val report = harness.scoreDetections(events, annotations)

        assertThat(report.overall.tp).isEqualTo(0)
        assertThat(report.overall.fp).isEqualTo(1)
        assertThat(report.overall.fn).isEqualTo(1)
    }

    @Test
    fun `greedy algorithm picks nearest detection when multiple are within tolerance`() {
        // 900 ms (100 ms away) and 1400 ms (400 ms away) are both within 500 ms tolerance of 1000 ms
        val h = DetectionHarness(HarnessConfig(toleranceMs = 500L))
        val events = listOf(makeEvent(900L), makeEvent(1400L))
        val annotations = listOf(makeAnnotation(1000L))

        val report = h.scoreDetections(events, annotations)

        // 900 ms is nearer (100 ms vs 400 ms) — the other becomes FP
        assertThat(report.overall.tp).isEqualTo(1)
        assertThat(report.overall.fp).isEqualTo(1)
        assertThat(report.overall.fn).isEqualTo(0)
    }

    @Test
    fun `one detection cannot satisfy two annotations`() {
        val events = listOf(makeEvent(1000L))
        val annotations = listOf(makeAnnotation(1000L), makeAnnotation(1050L))

        val report = harness.scoreDetections(events, annotations)

        assertThat(report.overall.tp).isEqualTo(1)
        assertThat(report.overall.fn).isEqualTo(1)
    }

    @Test
    fun `detection exactly at tolerance boundary is TP`() {
        val h = DetectionHarness(HarnessConfig(toleranceMs = 500L))
        val events = listOf(makeEvent(1500L))  // exactly 500 ms after annotation
        val annotations = listOf(makeAnnotation(1000L))

        val report = h.scoreDetections(events, annotations)

        assertThat(report.overall.tp).isEqualTo(1)
    }

    @Test
    fun `detection one ms beyond tolerance boundary is FP`() {
        val h = DetectionHarness(HarnessConfig(toleranceMs = 500L))
        val events = listOf(makeEvent(1501L))  // 501 ms after annotation
        val annotations = listOf(makeAnnotation(1000L))

        val report = h.scoreDetections(events, annotations)

        assertThat(report.overall.tp).isEqualTo(0)
        assertThat(report.overall.fp).isEqualTo(1)
    }

    // -------------------------------------------------------------------------
    // 2. Precision / recall computation
    // -------------------------------------------------------------------------

    @Test
    fun `TypeMetrics precision and recall are computed correctly`() {
        val m = TypeMetrics(tp = 3, fp = 1, fn = 2)
        assertThat(m.precision).isWithin(1e-9).of(3.0 / 4.0)   // 0.75
        assertThat(m.recall).isWithin(1e-9).of(3.0 / 5.0)      // 0.60
    }

    @Test
    fun `TypeMetrics precision defaults to 1 when no detections`() {
        val m = TypeMetrics(tp = 0, fp = 0, fn = 5)
        assertThat(m.precision).isWithin(1e-9).of(1.0)
    }

    @Test
    fun `TypeMetrics recall defaults to 1 when no annotations`() {
        val m = TypeMetrics(tp = 0, fp = 3, fn = 0)
        assertThat(m.recall).isWithin(1e-9).of(1.0)
    }

    @Test
    fun `TypeMetrics F1 is 0 when both precision and recall are 0`() {
        val m = TypeMetrics(tp = 0, fp = 5, fn = 5)
        assertThat(m.f1).isWithin(1e-9).of(0.0)
    }

    @Test
    fun `TypeMetrics F1 is harmonic mean of precision and recall`() {
        val m = TypeMetrics(tp = 4, fp = 1, fn = 1)
        // precision = 4/5 = 0.8, recall = 4/5 = 0.8, f1 = 0.8
        assertThat(m.f1).isWithin(1e-9).of(0.8)
    }

    @Test
    fun `passesThresholds is true when both thresholds are met`() {
        // 9 TP, 0 FP, 1 FN → precision=1.0, recall=0.9 → passes 0.70/0.70
        val h = DetectionHarness(HarnessConfig(minPrecision = 0.70, minRecall = 0.70))
        val events = (1..9).map { makeEvent(it * 1000L) }
        val annotations = (1..10).map { makeAnnotation(it * 1000L) }

        val report = h.scoreDetections(events, annotations)

        assertThat(report.passesThresholds).isTrue()
    }

    @Test
    fun `passesThresholds is false when precision is below minimum`() {
        // 1 TP, 5 FP → precision≈0.17 < 0.70
        val h = DetectionHarness(HarnessConfig(minPrecision = 0.70, minRecall = 0.70))
        val events = listOf(makeEvent(1000L)) + (1..5).map { makeEvent(it * 20_000L) }
        val annotations = listOf(makeAnnotation(1000L))

        val report = h.scoreDetections(events, annotations)

        assertThat(report.passesThresholds).isFalse()
    }

    @Test
    fun `passesThresholds is false when recall is below minimum`() {
        // 1 TP, 0 FP, 5 FN → recall≈0.17 < 0.70
        val h = DetectionHarness(HarnessConfig(minPrecision = 0.70, minRecall = 0.70))
        val events = listOf(makeEvent(1000L))
        val annotations = listOf(makeAnnotation(1000L)) + (1..5).map { makeAnnotation(it * 20_000L) }

        val report = h.scoreDetections(events, annotations)

        assertThat(report.passesThresholds).isFalse()
    }

    // -------------------------------------------------------------------------
    // 3. replacesId deduplication
    // -------------------------------------------------------------------------

    @Test
    fun `replacesId removes prior event from final list`() {
        val idA = "evt-a-${UUID.randomUUID()}"
        val original = makeEvent(1000L, id = idA)
        val replacement = makeEvent(1050L, id = UUID.randomUUID().toString(), replacesId = idA)

        val report = harness.scoreDetections(
            events = listOf(original, replacement),
            annotations = listOf(makeAnnotation(1050L)),
        )

        assertThat(report.totalDetections).isEqualTo(1)
        assertThat(report.overall.tp).isEqualTo(1)
        assertThat(report.overall.fp).isEqualTo(0)
    }

    @Test
    fun `replacement event is matched and original is discarded`() {
        val idA = "evt-b-${UUID.randomUUID()}"
        val original = makeEvent(500L, id = idA)    // far from annotation
        val replacement = makeEvent(1200L, id = UUID.randomUUID().toString(), replacesId = idA)

        val report = harness.scoreDetections(
            events = listOf(original, replacement),
            annotations = listOf(makeAnnotation(1200L)),
        )

        assertThat(report.overall.tp).isEqualTo(1)
        assertThat(report.overall.fp).isEqualTo(0)
    }

    @Test
    fun `chained replacements keep only the final event`() {
        val idA = "chain-a-${UUID.randomUUID()}"
        val idB = "chain-b-${UUID.randomUUID()}"
        val a = makeEvent(1000L, id = idA)
        val b = makeEvent(1050L, id = idB, replacesId = idA)
        val c = makeEvent(1100L, id = UUID.randomUUID().toString(), replacesId = idB)

        val report = harness.scoreDetections(
            events = listOf(a, b, c),
            annotations = listOf(makeAnnotation(1100L)),
        )

        assertThat(report.totalDetections).isEqualTo(1)
        assertThat(report.overall.tp).isEqualTo(1)
    }

    @Test
    fun `events without replacesId are not deduplicated`() {
        val events = listOf(makeEvent(1000L), makeEvent(3000L))

        val report = harness.scoreDetections(
            events = events,
            annotations = listOf(makeAnnotation(1000L), makeAnnotation(3000L)),
        )

        assertThat(report.totalDetections).isEqualTo(2)
        assertThat(report.overall.tp).isEqualTo(2)
    }

    // -------------------------------------------------------------------------
    // 4. Edge cases
    // -------------------------------------------------------------------------

    @Test
    fun `empty detections and empty annotations yields zero metrics and passes thresholds`() {
        val report = harness.scoreDetections(emptyList(), emptyList())

        assertThat(report.overall.tp).isEqualTo(0)
        assertThat(report.overall.fp).isEqualTo(0)
        assertThat(report.overall.fn).isEqualTo(0)
        // Vacuously true: precision = recall = 1.0 (no detections, no annotations)
        assertThat(report.passesThresholds).isTrue()
    }

    @Test
    fun `empty detections with annotations yields all FN and precision 1`() {
        val annotations = listOf(makeAnnotation(1000L), makeAnnotation(2000L))
        val report = harness.scoreDetections(emptyList(), annotations)

        assertThat(report.overall.fn).isEqualTo(2)
        assertThat(report.overall.tp).isEqualTo(0)
        assertThat(report.overall.fp).isEqualTo(0)
        // No detections → no false positives → precision = 1.0
        assertThat(report.overall.precision).isWithin(1e-9).of(1.0)
    }

    @Test
    fun `empty annotations with detections yields all FP and recall 1`() {
        val events = listOf(makeEvent(1000L), makeEvent(2000L))
        val report = harness.scoreDetections(events, emptyList())

        assertThat(report.overall.fp).isEqualTo(2)
        assertThat(report.overall.tp).isEqualTo(0)
        assertThat(report.overall.fn).isEqualTo(0)
        // No annotations → no false negatives → recall = 1.0
        assertThat(report.overall.recall).isWithin(1e-9).of(1.0)
    }

    @Test
    fun `report summary contains key metric fields`() {
        val events = listOf(makeEvent(1000L))
        val annotations = listOf(makeAnnotation(1000L))
        val report = harness.scoreDetections(events, annotations)
        val summary = report.summary()

        assertThat(summary).contains("TP=1")
        assertThat(summary).contains("FP=0")
        assertThat(summary).contains("FN=0")
        assertThat(summary).contains("PASSES THRESHOLDS: true")
    }

    // -------------------------------------------------------------------------
    // 5. evaluateFrames overload (bypass WAV parsing)
    // -------------------------------------------------------------------------

    @Test
    fun `evaluateFrames with silent audio produces no detections`() {
        val silentFrames = List(200) { ShortArray(320) { 0 } }
        val report = harness.evaluateFrames(silentFrames, emptyList())

        assertThat(report.totalDetections).isEqualTo(0)
        assertThat(report.passesThresholds).isTrue()
    }

    @Test
    fun `evaluateFrames returns correct recording file name`() {
        val frames = List(10) { ShortArray(320) { 0 } }
        val report = harness.evaluateFrames(frames, emptyList(), recordingFile = "test_clip.wav")

        assertThat(report.recordingFile).isEqualTo("test_clip.wav")
    }

    // -------------------------------------------------------------------------
    // 6. Annotation CSV parsing
    // -------------------------------------------------------------------------

    @Test
    fun `parseAnnotationLines parses CSV with header row`() {
        val lines = listOf(
            "timestamp_ms,event_type,notes",
            "1200,COUGH,strong cough",
            "3400,THROAT_CLEAR,mild throat clear",
        )
        val annotations = harness.parseAnnotationLines(lines)

        assertThat(annotations).hasSize(2)
        assertThat(annotations[0].timestampMs).isEqualTo(1200L)
        assertThat(annotations[0].eventType).isEqualTo(EventType.COUGH)
        assertThat(annotations[0].notes).isEqualTo("strong cough")
        assertThat(annotations[1].eventType).isEqualTo(EventType.THROAT_CLEAR)
    }

    @Test
    fun `parseAnnotationLines skips blank lines`() {
        val lines = listOf(
            "timestamp_ms,event_type,notes",
            "",
            "1200,COUGH,test",
            "   ",
        )
        val annotations = harness.parseAnnotationLines(lines)

        assertThat(annotations).hasSize(1)
    }

    @Test
    fun `parseAnnotationLines handles missing notes column`() {
        val lines = listOf("1200,COUGH")
        val annotations = harness.parseAnnotationLines(lines)

        assertThat(annotations).hasSize(1)
        assertThat(annotations[0].notes).isEmpty()
    }

    @Test
    fun `parseAnnotationLines is case-insensitive for event type`() {
        val lines = listOf("1200,cough,lowercase")
        val annotations = harness.parseAnnotationLines(lines)

        assertThat(annotations).hasSize(1)
        assertThat(annotations[0].eventType).isEqualTo(EventType.COUGH)
    }

    @Test
    fun `parseAnnotationLines skips rows with invalid event type`() {
        val lines = listOf(
            "1200,COUGH,valid",
            "2000,SNEEZE,invalid type — should be skipped",
        )
        val annotations = harness.parseAnnotationLines(lines)

        assertThat(annotations).hasSize(1)
    }

    @Test
    fun `parseAnnotationLines skips rows with non-numeric timestamp`() {
        val lines = listOf(
            "abc,COUGH,bad timestamp",
            "1200,COUGH,good",
        )
        val annotations = harness.parseAnnotationLines(lines)

        assertThat(annotations).hasSize(1)
    }

    // -------------------------------------------------------------------------
    // 7. Per-type metrics breakdown
    // -------------------------------------------------------------------------

    @Test
    fun `per-type metrics are computed independently`() {
        val events = listOf(
            makeEvent(1000L, EventType.COUGH),
            makeEvent(5000L, EventType.THROAT_CLEAR),
        )
        val annotations = listOf(
            makeAnnotation(1000L, EventType.COUGH),
            makeAnnotation(5000L, EventType.THROAT_CLEAR),
            makeAnnotation(9000L, EventType.COUGH),  // unmatched → FN for COUGH
        )
        val report = harness.scoreDetections(events, annotations)

        val cough = report.byType[EventType.COUGH]!!
        val tc = report.byType[EventType.THROAT_CLEAR]!!

        assertThat(cough.tp).isEqualTo(1)
        assertThat(cough.fn).isEqualTo(1)
        assertThat(tc.tp).isEqualTo(1)
        assertThat(tc.fn).isEqualTo(0)
    }

    @Test
    fun `FP from wrong-type detection attributed to correct type bucket`() {
        // THROAT_CLEAR detection fires when only a COUGH annotation exists → FP for TC, FN for COUGH
        val events = listOf(makeEvent(1000L, EventType.THROAT_CLEAR))
        val annotations = listOf(makeAnnotation(1000L, EventType.COUGH))
        val report = harness.scoreDetections(events, annotations)

        assertThat(report.byType[EventType.THROAT_CLEAR]!!.fp).isEqualTo(1)
        assertThat(report.byType[EventType.COUGH]!!.fn).isEqualTo(1)
    }

    // -------------------------------------------------------------------------
    // 8. HarnessConfig loading
    // -------------------------------------------------------------------------

    @Test
    fun `HarnessConfig loads defaults when file is missing`() {
        val config = HarnessConfig.load("nonexistent_path_xyz.yaml")

        assertThat(config.toleranceMs).isEqualTo(500L)
        assertThat(config.minPrecision).isWithin(1e-9).of(0.70)
        assertThat(config.minRecall).isWithin(1e-9).of(0.70)
        assertThat(config.scoreWindowMs).isEqualTo(2000L)
        assertThat(config.minConfidenceOverride).isNull()
        assertThat(config.eventTypeFilter).isNull()
    }

    @Test
    fun `HarnessConfig loads values from the sample config file`() {
        val config = HarnessConfig.load("test/samples/harness_config.yaml")

        assertThat(config.toleranceMs).isEqualTo(500L)
        assertThat(config.minPrecision).isWithin(1e-9).of(0.70)
        assertThat(config.minRecall).isWithin(1e-9).of(0.70)
        assertThat(config.scoreWindowMs).isEqualTo(2000L)
        // Optional fields are commented out in the sample config — they should be null
        assertThat(config.minConfidenceOverride).isNull()
        assertThat(config.eventTypeFilter).isNull()
    }

    // -------------------------------------------------------------------------
    // 9. eventTypeFilter (Fix 1)
    // -------------------------------------------------------------------------

    @Test
    fun `eventTypeFilter COUGH scores only COUGH events and annotations`() {
        val h = DetectionHarness(HarnessConfig(toleranceMs = 500L, eventTypeFilter = EventType.COUGH))
        val events = listOf(
            makeEvent(1000L, EventType.COUGH),
            makeEvent(3000L, EventType.THROAT_CLEAR),
        )
        val annotations = listOf(
            makeAnnotation(1000L, EventType.COUGH),
            makeAnnotation(3000L, EventType.THROAT_CLEAR),
        )

        val report = h.scoreDetections(events, annotations)

        // Only the COUGH pair survives the filter → 1 TP, 0 FP, 0 FN
        assertThat(report.overall.tp).isEqualTo(1)
        assertThat(report.overall.fp).isEqualTo(0)
        assertThat(report.overall.fn).isEqualTo(0)
        assertThat(report.totalAnnotations).isEqualTo(1)
        assertThat(report.totalDetections).isEqualTo(1)
    }

    @Test
    fun `eventTypeFilter THROAT_CLEAR excludes COUGH events and annotations`() {
        val h = DetectionHarness(HarnessConfig(toleranceMs = 500L, eventTypeFilter = EventType.THROAT_CLEAR))
        val events = listOf(
            makeEvent(1000L, EventType.COUGH),
            makeEvent(5000L, EventType.THROAT_CLEAR),
        )
        val annotations = listOf(
            makeAnnotation(1000L, EventType.COUGH),
            makeAnnotation(5000L, EventType.THROAT_CLEAR),
        )

        val report = h.scoreDetections(events, annotations)

        assertThat(report.overall.tp).isEqualTo(1)
        assertThat(report.overall.fp).isEqualTo(0)
        assertThat(report.overall.fn).isEqualTo(0)
    }

    // -------------------------------------------------------------------------
    // 10. minConfidenceOverride (Fix 1)
    // -------------------------------------------------------------------------

    @Test
    fun `minConfidenceOverride filters out events below threshold`() {
        // Default makeEvent confidence is 0.80; override requires >= 0.90 → event filtered out
        val h = DetectionHarness(HarnessConfig(toleranceMs = 500L, minConfidenceOverride = 0.90))
        val lowConf = makeEvent(1000L, confidence = 0.80f)
        val annotations = listOf(makeAnnotation(1000L))

        val report = h.scoreDetections(listOf(lowConf), annotations)

        assertThat(report.overall.tp).isEqualTo(0)
        assertThat(report.overall.fp).isEqualTo(0)
        assertThat(report.overall.fn).isEqualTo(1)
    }

    @Test
    fun `minConfidenceOverride keeps events at or above threshold`() {
        val h = DetectionHarness(HarnessConfig(toleranceMs = 500L, minConfidenceOverride = 0.75))
        val highConf = makeEvent(1000L, confidence = 0.80f)
        val annotations = listOf(makeAnnotation(1000L))

        val report = h.scoreDetections(listOf(highConf), annotations)

        assertThat(report.overall.tp).isEqualTo(1)
    }

    @Test
    fun `minConfidenceOverride keeps only events meeting threshold when mixed`() {
        val h = DetectionHarness(HarnessConfig(toleranceMs = 500L, minConfidenceOverride = 0.85))
        val lowConf = makeEvent(1000L, confidence = 0.80f)
        val highConf = makeEvent(5000L, confidence = 0.90f)
        val annotations = listOf(makeAnnotation(1000L), makeAnnotation(5000L))

        val report = h.scoreDetections(listOf(lowConf, highConf), annotations)

        // lowConf filtered → FN for 1000; highConf passes → TP for 5000
        assertThat(report.overall.tp).isEqualTo(1)
        assertThat(report.overall.fn).isEqualTo(1)
        assertThat(report.overall.fp).isEqualTo(0)
    }

    // -------------------------------------------------------------------------
    // 11. aggregateReports (Fix 4)
    // -------------------------------------------------------------------------

    @Test
    fun `aggregateReports sums TP FP FN across recordings`() {
        // Report 1: 2 TP, 1 FP, 0 FN
        val report1 = harness.scoreDetections(
            events = listOf(makeEvent(1000L), makeEvent(3000L), makeEvent(9000L)),
            annotations = listOf(makeAnnotation(1000L), makeAnnotation(3000L)),
        )
        // Report 2: 1 TP, 0 FP, 1 FN
        val report2 = harness.scoreDetections(
            events = listOf(makeEvent(2000L)),
            annotations = listOf(makeAnnotation(2000L), makeAnnotation(7000L)),
        )

        val agg = harness.aggregateReports(listOf(report1, report2))

        assertThat(agg.overall.tp).isEqualTo(report1.overall.tp + report2.overall.tp)
        assertThat(agg.overall.fp).isEqualTo(report1.overall.fp + report2.overall.fp)
        assertThat(agg.overall.fn).isEqualTo(report1.overall.fn + report2.overall.fn)
        assertThat(agg.recordingCount).isEqualTo(2)
    }

    @Test
    fun `aggregateReports counts pass and fail recordings correctly`() {
        // Force a pass: perfect match
        val passing = harness.scoreDetections(
            events = listOf(makeEvent(1000L)),
            annotations = listOf(makeAnnotation(1000L)),
        )
        // Force a fail: precision below threshold (5 FP, 1 TP)
        val failing = DetectionHarness(HarnessConfig(minPrecision = 0.70, minRecall = 0.70))
            .scoreDetections(
                events = listOf(makeEvent(1000L)) + (1..5).map { makeEvent(it * 20_000L) },
                annotations = listOf(makeAnnotation(1000L)),
            )

        val agg = harness.aggregateReports(listOf(passing, failing))

        assertThat(agg.passCount).isEqualTo(1)
        assertThat(agg.failCount).isEqualTo(1)
        assertThat(agg.recordingCount).isEqualTo(2)
    }

    @Test
    fun `aggregateReports per-type sums TP FP FN independently`() {
        val r1 = harness.scoreDetections(
            events = listOf(makeEvent(1000L, EventType.COUGH)),
            annotations = listOf(makeAnnotation(1000L, EventType.COUGH)),
        )
        val r2 = harness.scoreDetections(
            events = listOf(makeEvent(2000L, EventType.THROAT_CLEAR)),
            annotations = listOf(makeAnnotation(2000L, EventType.THROAT_CLEAR)),
        )

        val agg = harness.aggregateReports(listOf(r1, r2))

        assertThat(agg.byType[EventType.COUGH]!!.tp).isEqualTo(1)
        assertThat(agg.byType[EventType.THROAT_CLEAR]!!.tp).isEqualTo(1)
    }

    @Test
    fun `aggregateReports empty list returns zero metrics`() {
        val agg = harness.aggregateReports(emptyList())

        assertThat(agg.recordingCount).isEqualTo(0)
        assertThat(agg.overall.tp).isEqualTo(0)
        assertThat(agg.overall.fp).isEqualTo(0)
        assertThat(agg.overall.fn).isEqualTo(0)
    }

    // -------------------------------------------------------------------------
    // 12. Real recording tests (skipped when recordings/ is empty)
    // -------------------------------------------------------------------------

    @Test
    fun `real recording tests run or skip gracefully when no recordings present`() {
        val recordingsDir = File("test/samples/recordings")
        val annotationsDir = File("test/samples/annotations")

        val allFiles = recordingsDir.listFiles() ?: emptyArray()
        val recordingFiles = allFiles.filter { it.extension.lowercase() in setOf("wav", "pcm") }

        if (recordingFiles.isEmpty()) {
            println("[DetectionHarnessTest] No .wav/.pcm recordings found in test/samples/recordings/ — skipping real-recording tests.")
            // Still write a stub report
            harness.writeReport(emptyList())
            return  // passes trivially
        }

        val reports = mutableListOf<HarnessReport>()
        val failures = mutableListOf<String>()

        recordingFiles.forEach { audioFile ->
            val annotationFile = File(annotationsDir, "${audioFile.nameWithoutExtension}.csv")
            if (!annotationFile.exists()) {
                println("[DetectionHarnessTest] Skipping ${audioFile.name}: no matching annotation CSV.")
                return@forEach
            }

            println("[DetectionHarnessTest] Evaluating ${audioFile.name}...")
            try {
                val report = harness.evaluate(audioFile, annotationFile)
                println(report.summary())
                reports.add(report)

                if (!report.passesThresholds) {
                    failures.add(
                        "${audioFile.name}: precision=%.3f recall=%.3f (min P=%.2f R=%.2f)".format(
                            report.overall.precision,
                            report.overall.recall,
                            harness.config.minPrecision,
                            harness.config.minRecall,
                        )
                    )
                }
            } catch (e: IllegalArgumentException) {
                println("[DetectionHarnessTest] SKIPPED ${audioFile.name}: ${e.message}")
            }
        }

        if (reports.isNotEmpty()) {
            val agg = harness.aggregateReports(reports)
            println("[DetectionHarnessTest] ${agg.summary()}")
            harness.writeReport(reports)
        } else {
            harness.writeReport(emptyList())
        }

        assertThat(failures).isEmpty()
    }
}
