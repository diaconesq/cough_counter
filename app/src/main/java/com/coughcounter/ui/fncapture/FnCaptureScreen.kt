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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
    val wavPath by viewModel.wavPath.collectAsStateWithLifecycle()
    val markedPositionMs by viewModel.markedPositionMs.collectAsStateWithLifecycle()
    val isSaving by viewModel.isSaving.collectAsStateWithLifecycle()
    val waveform by viewModel.waveform.collectAsStateWithLifecycle()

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

            // ── Timeline: waveform (if loaded) or plain slider fallback ───────
            if (waveform.isNotEmpty()) {
                FnWaveformView(
                    bars = waveform,
                    positionMs = sliderPositionMs.toLong(),
                    durationMs = 30_000L,
                    onSeek = { ms ->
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

// ── FN Capture waveform view ────────────────────────────────────────────────

/**
 * Canvas-based waveform bar chart for the FN Capture 30-second clip.
 *
 * The filled portion (primary colour) represents audio up to [positionMs].
 * The position marker is the dividing line. Tap or drag to seek.
 */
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

        // Vertical position marker line
        val markerX = progressFraction * size.width
        drawLine(
            color = markerColor,
            start = Offset(markerX, 0f),
            end = Offset(markerX, size.height),
            strokeWidth = 2.dp.toPx(),
        )
    }
}
