package com.coughcounter.ui.about

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.coughcounter.BuildConfig

private data class ReleaseNote(val version: String, val notes: List<String>)

private val RELEASE_NOTES = listOf(
    ReleaseNote(
        "0.6.0",
        listOf(
            "ML-calibrated detection: per-type weights trained on 170 labeled clips",
            "Throat-clear accept threshold lowered to 0.50 — catches softer events",
            "Cough confidence now weights spectral flux more heavily (FP discriminator)",
            "Ambient noise suppression: faster trigger (1s window, 60% threshold)",
            "Noise suppression thread-safe — no more stale reads across threads",
            "Waveforms always visible in history list (not just during playback)",
            "'I Just Coughed' action button added to monitoring notification",
            "FN sheet: auto-starts playback 2s before peak on open",
            "Release notes validated automatically before every install",
            "Noise suppression offline test harness added (6 JVM tests)",
        ),
    ),
    ReleaseNote(
        "0.5.0",
        listOf(
            "False-positive suppression: REVIEW-zone events filtered out",
            "Ambient noise gate: mutes detection in sustained noisy environments",
            "External audio gate: mutes detection when music/podcasts are playing",
            "Always-visible waveforms pre-loaded for all history items",
            "FN sheet: auto-seeks to loudest part of the recording",
            "FN playback UI consolidated — matches history screen style",
            "Detection sound setting: None / Soft / Chime / Loud",
            "ML-calibrated detection: per-type confidence weights trained on 170 labeled clips",
            "Noisy-environment badge shown on monitoring row when muted",
        ),
    ),
    ReleaseNote(
        "0.4.0",
        listOf(
            "History merged into main screen",
            "App versioning with release notes (this screen)",
            "Changing event type now auto-marks as True Positive",
            "Monitoring status: red disc when active, pause icon when stopped",
            "Recent events (<3 min) shown prominently with live 'Xs ago' label",
            "Compact single-row event items with inline TP/FP chips",
            "Fixed: 'I Just Coughed' buffer alignment when ring buffer not yet full",
            "Fixed: stopping monitoring no longer shows 'mic unavailable' notification",
        ),
    ),
    ReleaseNote(
        "0.3.0",
        listOf(
            "Battery optimizations: 8 kHz audio, silence gate, thread priority",
            "Monitoring schedule (Settings screen)",
            "AudioSource A/B test toggle",
        ),
    ),
    ReleaseNote(
        "0.2.0",
        listOf(
            "Waveform visualization in history and FN capture",
            "Scrub to position by tapping/dragging waveform",
            "EventType toggle chip (Cough ↔ Throat Clear)",
        ),
    ),
    ReleaseNote(
        "0.1.0",
        listOf(
            "Cough and throat-clear detection",
            "Daily counts dashboard",
            "History with swipe-to-delete",
            "False-negative capture ('I Just Coughed')",
            "TP/FP/FN labeling and data export",
        ),
    ),
)

@Composable
fun AboutDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cough Counter") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = "Version ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "Release Notes",
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(8.dp))
                RELEASE_NOTES.forEach { release ->
                    Text(
                        text = "v${release.version}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    release.notes.forEach { note ->
                        Text(
                            text = "• $note",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    HorizontalDivider(modifier = Modifier.height(8.dp))
                    Spacer(Modifier.height(4.dp))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("OK") }
        },
    )
}
