package com.coughcounter.ui.fncapture

import android.media.MediaPlayer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coughcounter.domain.EventType
import kotlinx.coroutines.delay

/**
 * FnCaptureSheet — "Where was the cough?" bottom sheet.
 *
 * Opens as a [ModalBottomSheet] from the Dashboard when the user taps "I Just Coughed".
 * Displays a 30-second waveform timeline, play/pause, event type selector, and a
 * "Mark Here" button to save the position as a FALSE_NEGATIVE event.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FnCaptureSheet(
    onDismiss: () -> Unit,
    viewModel: FnCaptureViewModel = hiltViewModel(),
) {
    val wavPath by viewModel.wavPath.collectAsStateWithLifecycle()
    val markedPositionMs by viewModel.markedPositionMs.collectAsStateWithLifecycle()
    val isSaving by viewModel.isSaving.collectAsStateWithLifecycle()
    val waveform by viewModel.waveform.collectAsStateWithLifecycle()

    var selectedEventType by remember { mutableStateOf(EventType.COUGH) }
    var sliderPositionMs by remember { mutableStateOf(0f) }
    var isPlaying by remember { mutableStateOf(false) }
    val mediaPlayerHolder = remember { mutableStateOf<MediaPlayer?>(null) }

    // Dismiss sheet once event is saved
    LaunchedEffect(Unit) {
        viewModel.savedEvent.collect { onDismiss() }
    }

    // Auto-start playback when ViewModel emits the peak-seek position
    LaunchedEffect(Unit) {
        viewModel.autoPlay.collect { startMs ->
            val path = wavPath ?: return@collect
            val mp = mediaPlayerHolder.value ?: run {
                val newMp = MediaPlayer()
                try {
                    newMp.setDataSource(path)
                    newMp.prepare()
                    mediaPlayerHolder.value = newMp
                    newMp
                } catch (e: Exception) {
                    newMp.release()
                    return@collect
                }
            }
            mp.seekTo(startMs.toInt())
            mp.start()
            isPlaying = true
        }
    }

    // Release player and clear suppression when sheet is dismissed or wavPath changes
    DisposableEffect(wavPath) {
        onDispose {
            mediaPlayerHolder.value?.release()
            mediaPlayerHolder.value = null
            viewModel.onPlaybackStopped()
        }
    }

    // Playback suppression + position ticker combined
    LaunchedEffect(isPlaying) {
        if (isPlaying) {
            viewModel.onPlaybackStarted()
            while (isPlaying) {
                val mp = mediaPlayerHolder.value
                if (mp == null || !mp.isPlaying) { isPlaying = false; break }
                sliderPositionMs = mp.currentPosition.toFloat()
                viewModel.onPositionMarked(mp.currentPosition.toLong())
                delay(100L)
            }
        }
        viewModel.onPlaybackStopped()
    }

    // Sync slider to ViewModel's auto-seek position when waveform first loads
    LaunchedEffect(markedPositionMs) {
        val pos = markedPositionMs ?: return@LaunchedEffect
        if (!isPlaying) sliderPositionMs = pos.toFloat()
    }

    ModalBottomSheet(
        onDismissRequest = {
            mediaPlayerHolder.value?.release()
            mediaPlayerHolder.value = null
            viewModel.cancel()
            onDismiss()
        },
    ) {
        if (isSaving) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(40.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(modifier = Modifier.testTag("fn_saving_indicator"))
            }
            return@ModalBottomSheet
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Where was the cough?",
                style = MaterialTheme.typography.titleMedium,
            )

            // Waveform or fallback slider
            if (waveform.isNotEmpty()) {
                FnWaveformView(
                    bars = waveform,
                    positionMs = sliderPositionMs.toLong(),
                    durationMs = 30_000L,
                    onSeek = { ms: Long ->
                        sliderPositionMs = ms.toFloat()
                        viewModel.onPositionMarked(ms)
                        mediaPlayerHolder.value?.seekTo(ms.toInt())
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("fn_timeline_slider"),
                )
            } else {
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
            }

            // Position label + play/pause on one row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val posMs = sliderPositionMs.toLong()
                Text(
                    text = "%d:%02d / 0:30".format(posMs / 60_000L, (posMs % 60_000L) / 1_000L),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("fn_position_label"),
                )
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
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("fn_play_pause_button"),
                ) {
                    if (isPlaying) {
                        Icon(
                            imageVector = Icons.Filled.Pause,
                            contentDescription = "Pause",
                            modifier = Modifier.size(32.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = "Play",
                            modifier = Modifier.size(32.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            // Event type selector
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

            // Mark Here — taller button for easier tapping
            Button(
                onClick = {
                    if (markedPositionMs == null) viewModel.onPositionMarked(sliderPositionMs.toLong())
                    viewModel.saveAsFalseNegative(selectedEventType)
                },
                enabled = wavPath != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("fn_mark_here_button"),
            ) {
                Text("Mark Here")
            }

            TextButton(
                onClick = {
                    mediaPlayerHolder.value?.release()
                    mediaPlayerHolder.value = null
                    viewModel.cancel()
                    onDismiss()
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

// ── FN Capture waveform view ────────────────────────────────────────────────

@Composable
private fun FnWaveformView(
    bars: List<Float>,
    positionMs: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playedColor = MaterialTheme.colorScheme.primary
    val unplayedColor = MaterialTheme.colorScheme.surfaceVariant
    val markerColor = MaterialTheme.colorScheme.onSurface
    val progressFraction = if (durationMs > 0L) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Canvas(
        modifier = modifier
            .height(56.dp)
            .pointerInput(durationMs) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val fraction = (down.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                    onSeek((fraction * durationMs).toLong())
                    drag(down.id) { change ->
                        change.consume()
                        val frac = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                        onSeek((frac * durationMs).toLong())
                    }
                }
            },
    ) {
        if (bars.isEmpty()) return@Canvas
        val numBars = bars.size
        val gap = 1.dp.toPx()
        val totalGaps = gap * (numBars - 1)
        val barWidth = ((size.width - totalGaps) / numBars).coerceAtLeast(1f)

        bars.forEachIndexed { i, amplitude ->
            val x = i * (barWidth + gap)
            val barHeight = (amplitude * size.height * 0.9f).coerceAtLeast(2.dp.toPx())
            val top = (size.height - barHeight) / 2f
            val barFraction = x / size.width
            drawRect(
                color = if (barFraction <= progressFraction) playedColor else unplayedColor,
                topLeft = Offset(x, top),
                size = Size(barWidth, barHeight),
            )
        }

        val markerX = progressFraction * size.width
        drawLine(
            color = markerColor,
            start = Offset(markerX, 0f),
            end = Offset(markerX, size.height),
            strokeWidth = 2.dp.toPx(),
        )
    }
}
