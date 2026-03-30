package com.coughcounter.validation

import com.coughcounter.detection.CoughDetector
import com.coughcounter.detection.DetectionEvent
import com.coughcounter.detection.FeatureExtractor
import com.coughcounter.domain.EventType
import java.io.File
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Ground-truth annotation read from a sidecar CSV file.
 *
 * @property timestampMs  Time (ms from start of recording) at which the event occurred.
 * @property eventType    Expected event type (COUGH or THROAT_CLEAR).
 * @property notes        Optional free-text notes; ignored during matching.
 */
data class Annotation(
    val timestampMs: Long,
    val eventType: EventType,
    val notes: String = "",
)

/**
 * Runs the detection pipeline over a pre-recorded audio file and scores results
 * against a ground-truth annotation CSV.
 *
 * Design: JVM-only. Does NOT depend on Android AudioRecord or Context.
 * Uses [CoughDetector] + [FeatureExtractor] directly, feeding frames from a
 * WAV/PCM file reader.
 *
 * Supported audio formats:
 *   - WAV  (16-bit PCM mono 8 kHz, standard RIFF/WAVE header)
 *   - PCM  (raw 16-bit little-endian mono 8 kHz, no header)
 *
 * NOT supported: M4A/AAC. Convert with:
 *   ffmpeg -i input.m4a -ar 8000 -ac 1 -sample_fmt s16 output.wav
 *
 * Usage:
 * ```kotlin
 * val harness = DetectionHarness(config = HarnessConfig.load())
 * val report = harness.evaluate(
 *     audioFile = File("test/samples/recordings/my_recording.wav"),
 *     annotationFile = File("test/samples/annotations/my_recording.csv")
 * )
 * println(report.summary())
 * ```
 *
 * @param config  Tolerance and scoring configuration.
 */
class DetectionHarness(val config: HarnessConfig = HarnessConfig.load()) {

    // Audio constants (must match FeatureExtractor / thresholds.yaml framing section)
    private val frameLength = 160  // frame_length_samples @ 8 kHz = 20 ms

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /**
     * Evaluate a recording file against its annotation CSV.
     *
     * Parses WAV (16-bit PCM, mono, 8 kHz) or raw PCM (if WAV header absent/unrecognised).
     * Feeds samples through [FeatureExtractor] → [CoughDetector], then scores against annotations.
     *
     * @throws IllegalArgumentException if [audioFile] has an unsupported format (e.g. .m4a).
     */
    fun evaluate(audioFile: File, annotationFile: File): HarnessReport {
        val samples: List<Short> = parseAudioFile(audioFile)
        val annotations: List<Annotation> = parseAnnotationCsv(annotationFile)
        val frames: List<ShortArray> = samples.chunked(frameLength).map { chunk ->
            ShortArray(chunk.size) { chunk[it] }
        }
        return evaluateFrames(frames, annotations, recordingFile = audioFile.name)
    }

    /**
     * Evaluate pre-loaded raw PCM frames (each [ShortArray] is a chunk of 16-bit mono 8 kHz
     * samples). Bypasses WAV file parsing — useful for injecting test data directly.
     *
     * Each chunk is fed into [FeatureExtractor.processBuffer]; the resulting [FrameFeatures] are
     * passed to [CoughDetector.processFrame] frame-by-frame.
     *
     * @param frames        List of raw PCM sample chunks (ShortArray).
     * @param annotations   Ground-truth annotations to score against.
     * @param recordingFile Display name for the recording (used in the report).
     */
    fun evaluateFrames(
        frames: List<ShortArray>,
        annotations: List<Annotation>,
        recordingFile: String = "<synthetic>",
    ): HarnessReport {
        val events = runPipeline(frames)
        return scoreDetections(events, annotations, recordingFile)
    }

    /**
     * Score a list of [DetectionEvent]s against [annotations].
     *
     * Applies confidence override filter ([HarnessConfig.minConfidenceOverride]) and event-type
     * filter ([HarnessConfig.eventTypeFilter]) before deduplication, then runs the greedy
     * nearest-match algorithm.
     *
     * Exposed as `internal` so test code in this package can inject synthetic events directly
     * to test the matching and scoring logic in isolation.
     */
    internal fun scoreDetections(
        events: List<DetectionEvent>,
        annotations: List<Annotation>,
        recordingFile: String = "<synthetic>",
    ): HarnessReport {
        // Apply confidence threshold override as a post-filter when events are injected directly
        val confidenceFiltered = if (config.minConfidenceOverride != null) {
            events.filter { it.confidence >= config.minConfidenceOverride.toFloat() }
        } else {
            events
        }

        // Apply event-type filter to both detections and annotations
        val filteredEvents = if (config.eventTypeFilter != null) {
            confidenceFiltered.filter { it.type == config.eventTypeFilter }
        } else {
            confidenceFiltered
        }
        val filteredAnnotations = if (config.eventTypeFilter != null) {
            annotations.filter { it.eventType == config.eventTypeFilter }
        } else {
            annotations
        }

        val deduped = deduplicateEvents(filteredEvents)
        val matchResult = greedyMatch(deduped, filteredAnnotations)
        return buildReport(recordingFile, deduped, filteredAnnotations, matchResult)
    }

    /**
     * Compute a cross-recording [AggregateReport] by summing TP/FP/FN across all [reports]
     * per [EventType] and for the overall, then recomputing precision/recall/F1 from totals.
     */
    fun aggregateReports(reports: List<HarnessReport>): AggregateReport {
        val byType: Map<EventType, TypeMetrics> = EventType.values().associateWith { type ->
            TypeMetrics(
                tp = reports.sumOf { it.byType[type]?.tp ?: 0 },
                fp = reports.sumOf { it.byType[type]?.fp ?: 0 },
                fn = reports.sumOf { it.byType[type]?.fn ?: 0 },
            )
        }
        val overall = TypeMetrics(
            tp = reports.sumOf { it.overall.tp },
            fp = reports.sumOf { it.overall.fp },
            fn = reports.sumOf { it.overall.fn },
        )
        return AggregateReport(
            byType = byType,
            overall = overall,
            recordingCount = reports.size,
            passCount = reports.count { it.passesThresholds },
            failCount = reports.count { !it.passesThresholds },
        )
    }

    /**
     * Write a markdown validation report to [outputFile] (default: `docs/qa/sample-validation-report.md`).
     *
     * If [reports] is empty a stub report is written noting "No recordings processed".
     * Parent directories are created automatically.
     */
    fun writeReport(
        reports: List<HarnessReport>,
        outputFile: File = File("docs/qa/sample-validation-report.md"),
    ) {
        outputFile.parentFile?.mkdirs()
        outputFile.writeText(buildMarkdownReport(reports))
    }

    // -------------------------------------------------------------------------
    // DSP pipeline
    // -------------------------------------------------------------------------

    private fun runPipeline(frames: List<ShortArray>): List<DetectionEvent> {
        val featureExtractor = FeatureExtractor()
        val coughDetector = CoughDetector()
        featureExtractor.reset()
        coughDetector.reset()

        // Apply confidence-threshold override from config (Fix 1)
        config.minConfidenceOverride?.let { override ->
            coughDetector.coughAcceptThreshold = override.toFloat()
            coughDetector.throatClearAcceptThreshold = override.toFloat()
        }

        val events = mutableListOf<DetectionEvent>()
        var frameIndex = 0

        for (chunk in frames) {
            val frameFeatures = featureExtractor.processBuffer(chunk)
            for (features in frameFeatures) {
                val event = coughDetector.processFrame(features, frameIndex)
                frameIndex++
                if (event != null) events.add(event)
            }
        }
        return events
    }

    // -------------------------------------------------------------------------
    // replacesId deduplication (dsp-spec.md §10 / DetectionCoordinator merge semantics)
    // -------------------------------------------------------------------------

    /**
     * Apply [DetectionEvent.replacesId] semantics.
     *
     * Maintains a [LinkedHashMap] keyed by event [DetectionEvent.id].
     * When an event carries a non-null [DetectionEvent.replacesId], the prior event with that id
     * is removed before inserting the new one.
     * Final list is the map values sorted by [DetectionEvent.onsetTimeS].
     */
    private fun deduplicateEvents(events: List<DetectionEvent>): List<DetectionEvent> {
        val map = LinkedHashMap<String, DetectionEvent>()
        for (event in events) {
            event.replacesId?.let { map.remove(it) }
            map[event.id] = event
        }
        return map.values.sortedBy { it.onsetTimeS }
    }

    // -------------------------------------------------------------------------
    // Greedy nearest-match algorithm
    // -------------------------------------------------------------------------

    private data class MatchResult(
        /** TP pairs: each (Annotation, DetectionEvent) that matched within tolerance. */
        val tpPairs: List<Pair<Annotation, DetectionEvent>>,
        /** FP: detections that did not match any annotation. */
        val fpDetections: List<DetectionEvent>,
        /** FN: annotations that were not matched by any detection. */
        val fnAnnotations: List<Annotation>,
    )

    /**
     * Greedy nearest-match algorithm:
     * - Type-aware: a detection can only match an annotation of the same [EventType].
     * - Annotations are processed in timestamp order.
     * - For each annotation, the nearest unmatched detection of the same type within
     *   [HarnessConfig.toleranceMs] is chosen.
     * - Each detection can be used at most once.
     */
    private fun greedyMatch(
        detections: List<DetectionEvent>,
        annotations: List<Annotation>,
    ): MatchResult {
        val sortedAnnotations = annotations.sortedBy { it.timestampMs }
        val sortedDetections = detections.sortedBy { (it.onsetTimeS * 1000).roundToLong() }

        val usedDetectionIds = mutableSetOf<String>()
        val tpPairs = mutableListOf<Pair<Annotation, DetectionEvent>>()

        for (annotation in sortedAnnotations) {
            var bestDetection: DetectionEvent? = null
            var bestDistance = Long.MAX_VALUE

            for (detection in sortedDetections) {
                if (detection.id in usedDetectionIds) continue
                if (detection.type != annotation.eventType) continue

                val detectionMs = (detection.onsetTimeS * 1000).roundToLong()
                val distance = abs(detectionMs - annotation.timestampMs)
                if (distance <= config.toleranceMs && distance < bestDistance) {
                    bestDistance = distance
                    bestDetection = detection
                }
            }

            if (bestDetection != null) {
                tpPairs.add(annotation to bestDetection)
                usedDetectionIds.add(bestDetection.id)
            }
        }

        val fpDetections = sortedDetections.filter { it.id !in usedDetectionIds }
        val matchedAnnotations = tpPairs.map { it.first }.toSet()
        val fnAnnotations = sortedAnnotations.filter { it !in matchedAnnotations }

        return MatchResult(tpPairs, fpDetections, fnAnnotations)
    }

    // -------------------------------------------------------------------------
    // Report building
    // -------------------------------------------------------------------------

    private fun buildReport(
        recordingFile: String,
        detections: List<DetectionEvent>,
        annotations: List<Annotation>,
        matchResult: MatchResult,
    ): HarnessReport {
        val byType: Map<EventType, TypeMetrics> = EventType.values().associateWith { type ->
            val tp = matchResult.tpPairs.count { (ann, _) -> ann.eventType == type }
            val fp = matchResult.fpDetections.count { it.type == type }
            val fn = matchResult.fnAnnotations.count { it.eventType == type }
            TypeMetrics(tp, fp, fn)
        }

        val overall = TypeMetrics(
            tp = matchResult.tpPairs.size,
            fp = matchResult.fpDetections.size,
            fn = matchResult.fnAnnotations.size,
        )

        // Signed latency: detection_onset_ms − annotation_timestamp_ms
        val latencies: List<Long> = matchResult.tpPairs.map { (ann, det) ->
            (det.onsetTimeS * 1000).roundToLong() - ann.timestampMs
        }
        val latencyStats = computeLatencyStats(latencies)

        val passesThresholds =
            overall.precision >= config.minPrecision && overall.recall >= config.minRecall

        return HarnessReport(
            recordingFile = recordingFile,
            totalAnnotations = annotations.size,
            totalDetections = detections.size,
            byType = byType,
            overall = overall,
            latencyStats = latencyStats,
            passesThresholds = passesThresholds,
        )
    }

    private fun computeLatencyStats(latenciesMs: List<Long>): LatencyStats {
        if (latenciesMs.isEmpty()) return LatencyStats(0.0, 0.0, 0.0, 0)
        val sorted = latenciesMs.map { it.toDouble() }.sorted()
        return LatencyStats(
            p50Ms = percentile(sorted, 50.0),
            p95Ms = percentile(sorted, 95.0),
            maxMs = sorted.last(),
            samples = sorted.size,
        )
    }

    /** Linear interpolation percentile over a pre-sorted list. */
    private fun percentile(sorted: List<Double>, pct: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val scaledIdx = pct / 100.0 * (sorted.size - 1)
        val lo = scaledIdx.toInt().coerceIn(0, sorted.size - 1)
        val hi = (lo + 1).coerceAtMost(sorted.size - 1)
        val frac = scaledIdx - lo
        return sorted[lo] + (sorted[hi] - sorted[lo]) * frac
    }

    // -------------------------------------------------------------------------
    // Markdown report writer (Fix 2)
    // -------------------------------------------------------------------------

    private fun buildMarkdownReport(reports: List<HarnessReport>): String = buildString {
        appendLine("# Sample Validation Report")
        appendLine("Generated: ${Instant.now()}")
        appendLine(
            "Config: tolerance_ms=${config.toleranceMs}, " +
            "min_precision=%.2f, min_recall=%.2f, score_window_ms=${config.scoreWindowMs}".format(
                config.minPrecision, config.minRecall
            )
        )
        appendLine()

        if (reports.isEmpty()) {
            appendLine("_No recordings processed._")
            return@buildString
        }

        appendLine("## Per-Recording Results")
        appendLine()

        for (r in reports) {
            appendLine("### ${r.recordingFile}")
            appendLine("- Annotations: ${r.totalAnnotations} | Detections: ${r.totalDetections}")
            r.byType.forEach { (type, m) ->
                appendLine(
                    "- %s: precision=%.2f, recall=%.2f, F1=%.2f (TP=%d FP=%d FN=%d)".format(
                        type.name, m.precision, m.recall, m.f1, m.tp, m.fp, m.fn
                    )
                )
            }
            with(r.overall) {
                appendLine(
                    "- Overall: precision=%.2f, recall=%.2f, F1=%.2f".format(
                        precision, recall, f1
                    )
                )
            }
            with(r.latencyStats) {
                appendLine(
                    "- Latency p50=%.0fms p95=%.0fms max=%.0fms (%d samples)".format(
                        p50Ms, p95Ms, maxMs, samples
                    )
                )
            }
            val statusLabel = if (r.passesThresholds) "PASS ✓" else "FAIL ✗"
            appendLine("- Status: $statusLabel")
            appendLine()
        }

        val agg = aggregateReports(reports)
        appendLine("## Aggregate (all recordings)")
        agg.byType.forEach { (type, m) ->
            appendLine(
                "- %s: precision=%.2f recall=%.2f F1=%.2f".format(
                    type.name, m.precision, m.recall, m.f1
                )
            )
        }
        with(agg.overall) {
            appendLine(
                "- Overall: precision=%.2f recall=%.2f F1=%.2f".format(
                    precision, recall, f1
                )
            )
        }
        appendLine("- Recordings: ${agg.recordingCount} total, ${agg.passCount} passed, ${agg.failCount} failed")
    }

    // -------------------------------------------------------------------------
    // WAV / raw PCM parsing  (no android.* imports)
    // -------------------------------------------------------------------------

    /**
     * Read audio samples from [file].
     *
     * Supported formats:
     *   - WAV: standard 44-byte RIFF/WAVE header, 16-bit PCM mono 16 kHz.
     *   - PCM: raw 16-bit little-endian mono 16 kHz (no header).
     *
     * @throws IllegalArgumentException if [file] is an M4A/AAC file, which cannot be decoded
     *   by the JVM-only harness.
     *
     * @return Flat list of 16-bit samples (not normalised — still raw int16 range).
     */
    private fun parseAudioFile(file: File): List<Short> {
        if (file.extension.lowercase() == "m4a") {
            throw IllegalArgumentException(
                "M4A format is not supported by the JVM-only harness. " +
                "Convert to 16kHz mono WAV first: " +
                "  ffmpeg -i \"${file.name}\" -ar 8000 -ac 1 -sample_fmt s16 \"${file.nameWithoutExtension}.wav\""
            )
        }
        val bytes = file.readBytes()
        val dataOffset: Int = if (isRiffWave(bytes)) {
            findDataChunkOffset(bytes) ?: 44
        } else {
            0  // raw PCM
        }
        return readLittleEndianInt16Samples(bytes, dataOffset)
    }

    private fun isRiffWave(bytes: ByteArray): Boolean =
        bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() && bytes[9] == 'A'.code.toByte() &&
                bytes[10] == 'V'.code.toByte() && bytes[11] == 'E'.code.toByte()

    /**
     * Walk the RIFF chunk list starting at offset 12 to locate the "data" chunk.
     * Returns the offset of the first audio sample byte (i.e., after the "data" chunk header).
     */
    private fun findDataChunkOffset(bytes: ByteArray): Int? {
        var pos = 12  // skip RIFF header (4 bytes id + 4 bytes size + 4 bytes "WAVE")
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = readLittleEndianInt32(bytes, pos + 4)
            if (id == "data") return pos + 8  // offset to first sample byte
            pos += 8 + chunkSize
            if (chunkSize < 0) break  // malformed; bail out
        }
        return null
    }

    private fun readLittleEndianInt32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun readLittleEndianInt16Samples(bytes: ByteArray, startOffset: Int): List<Short> {
        val result = mutableListOf<Short>()
        var pos = startOffset
        while (pos + 1 < bytes.size) {
            val lo = bytes[pos].toInt() and 0xFF
            val hi = bytes[pos + 1].toInt()  // signed high byte for sign extension
            result.add((lo or (hi shl 8)).toShort())
            pos += 2
        }
        return result
    }

    // -------------------------------------------------------------------------
    // Annotation CSV parsing
    // -------------------------------------------------------------------------

    /** Parse [file] as a ground-truth annotation CSV. */
    fun parseAnnotationCsv(file: File): List<Annotation> =
        parseAnnotationLines(file.readLines())

    /**
     * Parse annotation CSV lines.
     *
     * Expected columns: `timestamp_ms, event_type[, notes]`.
     * First line is treated as a header if its first column is "timestamp_ms" (case-insensitive).
     * Blank lines and malformed rows are silently skipped.
     *
     * Exposed as `internal` for unit testing without a file system.
     */
    internal fun parseAnnotationLines(lines: List<String>): List<Annotation> {
        val nonEmpty = lines.filter { it.isNotBlank() }
        // Detect and skip header row
        val hasHeader = nonEmpty.firstOrNull()
            ?.split(",")?.firstOrNull()?.trim()
            ?.equals("timestamp_ms", ignoreCase = true) == true
        val dataLines = if (hasHeader) nonEmpty.drop(1) else nonEmpty

        return dataLines.mapNotNull { line ->
            val parts = line.split(",", limit = 3)
            if (parts.size < 2) return@mapNotNull null
            val timestampMs = parts[0].trim().toLongOrNull() ?: return@mapNotNull null
            val eventType = runCatching {
                EventType.valueOf(parts[1].trim().uppercase())
            }.getOrNull() ?: return@mapNotNull null
            val notes = if (parts.size >= 3) parts[2].trim() else ""
            Annotation(timestampMs, eventType, notes)
        }
    }
}
