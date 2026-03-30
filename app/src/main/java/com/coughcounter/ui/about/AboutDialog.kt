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
        "0.4.0",
        listOf(
            "History merged into main screen",
            "App versioning with release notes (this screen)",
            "Changing event type now auto-marks as True Positive",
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
