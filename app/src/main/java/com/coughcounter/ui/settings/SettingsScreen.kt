package com.coughcounter.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel

/**
 * Settings screen exposing:
 *  - Monitoring schedule (enable/disable + start/end hour sliders)  — Opt 6
 *  - Audio source A/B test toggle (MIC vs VOICE_RECOGNITION)        — Opt 8
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit = {},
) {
    val scheduleEnabled by viewModel.scheduleEnabled.collectAsState()
    val startHour by viewModel.startHour.collectAsState()
    val endHour by viewModel.endHour.collectAsState()
    val useVoiceRecognition by viewModel.useVoiceRecognition.collectAsState()
    val detectionSound by viewModel.detectionSound.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // ── Monitoring schedule ────────────────────────────────────────────
            Text("Monitoring Schedule", style = MaterialTheme.typography.titleMedium)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Enable schedule", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = scheduleEnabled, onCheckedChange = viewModel::setScheduleEnabled)
            }

            if (scheduleEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Start hour (0–23)", style = MaterialTheme.typography.bodySmall)
                        Slider(
                            value = startHour.toFloat(),
                            onValueChange = { viewModel.setStartHour(it.toInt()) },
                            valueRange = 0f..23f,
                            steps = 22,
                        )
                        Text("%02d:00".format(startHour), style = MaterialTheme.typography.bodySmall)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("End hour (0–23)", style = MaterialTheme.typography.bodySmall)
                        Slider(
                            value = endHour.toFloat(),
                            onValueChange = { viewModel.setEndHour(it.toInt()) },
                            valueRange = 0f..23f,
                            steps = 22,
                        )
                        Text("%02d:00".format(endHour), style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text(
                    text = "Monitoring active: %02d:00 – %02d:00".format(startHour, endHour),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider()

            // ── Audio source A/B test ─────────────────────────────────────────
            Text("Audio Source (A/B Test)", style = MaterialTheme.typography.titleMedium)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        "Use VOICE_RECOGNITION source",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = if (useVoiceRecognition) {
                            "Active (lower battery on some devices)"
                        } else {
                            "Default MIC source"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = useVoiceRecognition,
                    onCheckedChange = viewModel::setUseVoiceRecognition,
                )
            }
            if (useVoiceRecognition) {
                Text(
                    text = "⚠ Restart monitoring for this to take effect.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            HorizontalDivider()

            // ── Detection sound ───────────────────────────────────────────────
            Text("Detection Sound", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "Chime played when a cough or throat-clear is detected.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val soundOptions = listOf(
                "none"  to "None",
                "soft"  to "Soft",
                "chime" to "Chime",
                "loud"  to "Loud",
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                soundOptions.forEach { (value, label) ->
                    FilterChip(
                        selected = detectionSound == value,
                        onClick = { viewModel.setDetectionSound(value) },
                        label = { Text(label) },
                    )
                }
            }
        }
    }
}
