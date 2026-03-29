package com.coughcounter.ui.fncapture

import android.media.MediaPlayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.coughcounter.domain.EventType
import kotlinx.coroutines.delay

/**
 * FnCaptureScreen — "Where was the cough?"
 *
 * Displays a 30-second timeline Slider so the user can scrub to the position of the missed
 * cough, select the event type, and tap "Mark Here" to save it as a [EventLabel.FALSE_NEGATIVE]
 * [com.coughcounter.data.model.CoughEvent].
 *
 * The WAV path is provided by [FnCaptureViewModel] (sourced from [com.coughcounter.monitoring.MissedCoughSignal]),
 * not as a nav argument, to avoid exceeding argument-size limits for long file paths.
 *
 * MediaPlayer is created lazily on first play and released via [DisposableEffect] to prevent
 * resource leaks on navigation or configuration changes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FnCaptureScreen(
    viewModel: FnCaptureViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit = {},
) {
    val wavPath by viewModel.wavPath.collectAsState()
    val markedPositionMs by viewModel.markedPositionMs.collectAsState()
    val isSaving by viewModel.isSaving.collectAsState()

    var selectedEventType by remember { mutableStateOf(EventType.COUGH) }
    var sliderPositionMs by remember { mutableStateOf(0f) }
    var isPlaying by remember { mutableStateOf(false) }

    // Mutable holder for the MediaPlayer — null until first play
    val mediaPlayerHolder = remember { mutableStateOf<MediaPlayer?>(null) }

    // Navigate back once the event has been saved
    LaunchedEffect(Unit) {
        viewModel.savedEvent.collect {
            onNavigateBack()
        }
    }

    // Release MediaPlayer when the composable leaves the composition or wavPath changes
    DisposableEffect(wavPath) {
        onDispose {
            mediaPlayerHolder.value?.release()
            mediaPlayerHolder.value = null
        }
    }

    // Periodically sync slider position while playing
    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            val mp = mediaPlayerHolder.value
            if (mp == null || !mp.isPlaying) {
                isPlaying = false
                break
            }
            val currentMs = mp.currentPosition.toFloat()
            sliderPositionMs = currentMs
            viewModel.onPositionMarked(currentMs.toLong())
            delay(100L)
        }
    }

    // ── Loading overlay while saving ─────────────────────────────────────────
    if (isSaving) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(modifier = Modifier.testTag("fn_saving_indicator"))
        }
        return
    }

    // ── Main content ─────────────────────────────────────────────────────────
    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Where was the cough?") })
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {

            // ── Timeline slider ───────────────────────────────────────────────
            Slider(
                value = sliderPositionMs,
                onValueChange = { ms ->
                    sliderPositionMs = ms
                    viewModel.onPositionMarked(ms.toLong())
                    mediaPlayerHolder.value?.seekTo(ms.toInt())
                },
                valueRange = 0f..30_000f,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("fn_timeline_slider"),
            )

            // Position label e.g. "0:15 / 0:30"
            val posMs = sliderPositionMs.toLong()
            val posMin = posMs / 60_000L
            val posSec = (posMs % 60_000L) / 1_000L
            Text(
                text = "%d:%02d / 0:30".format(posMin, posSec),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("fn_position_label"),
            )

            // ── Play / Pause ──────────────────────────────────────────────────
            IconButton(
                onClick = {
                    val path = wavPath ?: return@IconButton
                    if (isPlaying) {
                        mediaPlayerHolder.value?.pause()
                        isPlaying = false
                    } else {
                        val mp = mediaPlayerHolder.value ?: run {
                            val newMp = MediaPlayer()
                            try {
                                newMp.setDataSource(path)
                                newMp.prepare()
                                mediaPlayerHolder.value = newMp
                                newMp
                            } catch (e: Exception) {
                                newMp.release()
                                return@IconButton
                            }
                        }
                        mp.seekTo(sliderPositionMs.toInt())
                        mp.start()
                        isPlaying = true
                    }
                },
                modifier = Modifier.testTag("fn_play_pause_button"),
            ) {
                if (isPlaying) {
                    // "■" pause indicator — text-based to avoid extended icons dependency
                    Text("⏸", style = MaterialTheme.typography.titleMedium)
                } else {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Play",
                    )
                }
            }

            // ── Event type selector ───────────────────────────────────────────
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.testTag("fn_event_type_row"),
            ) {
                FilterChip(
                    selected = selectedEventType == EventType.COUGH,
                    onClick = { selectedEventType = EventType.COUGH },
                    label = { Text("Cough") },
                    modifier = Modifier.testTag("fn_chip_cough"),
                )
                FilterChip(
                    selected = selectedEventType == EventType.THROAT_CLEAR,
                    onClick = { selectedEventType = EventType.THROAT_CLEAR },
                    label = { Text("Throat Clear") },
                    modifier = Modifier.testTag("fn_chip_throat_clear"),
                )
            }

            Spacer(Modifier.weight(1f))

            // ── Mark Here ─────────────────────────────────────────────────────
            Button(
                onClick = {
                    // Ensure the current slider position is recorded before saving
                    if (markedPositionMs == null) {
                        viewModel.onPositionMarked(sliderPositionMs.toLong())
                    }
                    viewModel.saveAsFalseNegative(selectedEventType)
                },
                enabled = wavPath != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("fn_mark_here_button"),
            ) {
                Text("Mark Here")
            }

            // ── Cancel ────────────────────────────────────────────────────────
            OutlinedButton(
                onClick = {
                    mediaPlayerHolder.value?.release()
                    mediaPlayerHolder.value = null
                    viewModel.cancel()
                    onNavigateBack()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("fn_cancel_button"),
            ) {
                Text("Cancel")
            }
        }
    }
}
