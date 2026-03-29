package com.coughcounter.validation

import com.coughcounter.domain.EventType
import java.io.File

/**
 * Configuration for the detection validation harness.
 *
 * Loaded from [test/samples/harness_config.yaml] using a minimal flat key:value parser.
 * Falls back to safe defaults if the file is not found.
 *
 * @property toleranceMs             ±ms window for a detection to count as matching an annotation.
 * @property minPrecision            Minimum acceptable precision (TP / (TP + FP)).
 * @property minRecall               Minimum acceptable recall (TP / (TP + FN)).
 * @property scoreWindowMs           Anti-duplicate suppression window (must match thresholds.yaml).
 * @property minConfidenceOverride   If set, overrides [CoughDetector.acceptThreshold] at runtime
 *                                   and also post-filters any injected [DetectionEvent]s by
 *                                   confidence ≥ this value.
 * @property eventTypeFilter         If set, only events and annotations of this [EventType] are
 *                                   included in scoring.
 */
data class HarnessConfig(
    val toleranceMs: Long = 500L,
    val minPrecision: Double = 0.70,
    val minRecall: Double = 0.70,
    val scoreWindowMs: Long = 2000L,
    val minConfidenceOverride: Double? = null,
    val eventTypeFilter: EventType? = null,
) {
    companion object {
        private const val DEFAULT_CONFIG_PATH = "test/samples/harness_config.yaml"

        /**
         * Load config from [path]. Returns defaults if the file is not found or cannot be parsed.
         *
         * Parses flat `key: value  # optional comment` YAML lines only.
         * No external YAML library required.
         */
        fun load(path: String = DEFAULT_CONFIG_PATH): HarnessConfig {
            val file = File(path)
            if (!file.exists()) return HarnessConfig()

            val values: Map<String, String> = file.readLines()
                .filter { line -> line.contains(":") && !line.trimStart().startsWith("#") }
                .associate { line ->
                    val colonIdx = line.indexOf(':')
                    val key = line.substring(0, colonIdx).trim()
                    // Strip inline comment after value
                    val rawValue = line.substring(colonIdx + 1)
                    val value = rawValue.split("#").first().trim()
                    key to value
                }

            return HarnessConfig(
                toleranceMs = values["tolerance_ms"]?.toLongOrNull() ?: 500L,
                minPrecision = values["min_precision"]?.toDoubleOrNull() ?: 0.70,
                minRecall = values["min_recall"]?.toDoubleOrNull() ?: 0.70,
                scoreWindowMs = values["score_window_ms"]?.toLongOrNull() ?: 2000L,
                minConfidenceOverride = values["min_confidence_override"]?.toDoubleOrNull(),
                eventTypeFilter = values["event_type_filter"]
                    ?.takeIf { it.isNotBlank() }
                    ?.let { runCatching { EventType.valueOf(it.uppercase()) }.getOrNull() },
            )
        }
    }
}
