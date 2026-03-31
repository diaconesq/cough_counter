package com.coughcounter.ui.history

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.EventLabel
import com.coughcounter.domain.EventType
import com.coughcounter.domain.toggle
import com.coughcounter.ui.correction.CorrectionBottomSheet
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * History screen: date selector, daily summary, event list with swipe-to-delete,
 * and navigation into the Correction bottom sheet.
 *
 * An overflow menu in the TopAppBar provides an "Export data" item that navigates to
 * [com.coughcounter.ui.export.ExportScreen].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    viewModel: HistoryViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit = {},
    onNavigateToExport: () -> Unit = {},
) {
    val selectedDate by viewModel.selectedDate.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()
    val summary by viewModel.dailySummary.collectAsStateWithLifecycle()
    val playbackState by viewModel.snippetPlaybackState.collectAsStateWithLifecycle()
    val waveforms by viewModel.snippetWaveforms.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    DisposableEffect(Unit) {
        onDispose { viewModel.stopSnippet() }
    }

    var deletedEvent by remember { mutableStateOf<CoughEvent?>(null) }
    var selectedEvent by remember { mutableStateOf<CoughEvent?>(null) }
    var overflowMenuExpanded by remember { mutableStateOf(false) }

    // Show "Event deleted" snackbar with Undo action (5-second undo window)
    LaunchedEffect(deletedEvent) {
        val event = deletedEvent ?: return@LaunchedEffect
        var undoAvailable = true
        val job = launch {
            delay(5_000L)
            undoAvailable = false
        }
        val result = snackbarHostState.showSnackbar(
            message = "Event deleted",
            actionLabel = "Undo",
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed && undoAvailable) {
            job.cancel()
            viewModel.undoDelete(event)
        }
        job.cancel()
        deletedEvent = null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("History") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { overflowMenuExpanded = true },
                        modifier = Modifier.testTag("history_overflow_menu"),
                    ) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "More options")
                    }
                    DropdownMenu(
                        expanded = overflowMenuExpanded,
                        onDismissRequest = { overflowMenuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Export data") },
                            onClick = {
                                overflowMenuExpanded = false
                                onNavigateToExport()
                            },
                            modifier = Modifier.testTag("history_menu_export"),
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            DateSelectorRow(
                selectedDate = selectedDate,
                onDateSelected = viewModel::selectDate,
            )

            DailySummaryRow(summary = summary)

            HorizontalDivider()

            if (events.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("empty_state"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No events recorded for this day",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("events_list"),
                ) {
                    items(events, key = { it.id }) { event ->
                        event.snippetPath?.let { path ->
                            LaunchedEffect(event.id) { viewModel.preloadWaveform(event.id, path) }
                        }
                        SwipeToDeleteEventItem(
                            event = event,
                            playbackState = playbackState,
                            waveform = waveforms[event.id] ?: emptyList(),
                            onDelete = {
                                deletedEvent = event
                                viewModel.deleteEvent(event.id)
                            },
                            onClick = { selectedEvent = event },
                            onLabelEvent = viewModel::labelEvent,
                            onEventTypeChange = viewModel::updateEventType,
                            onPlaySnippet = viewModel::playSnippet,
                            onPauseSnippet = viewModel::pauseSnippet,
                            onResumeSnippet = viewModel::resumeSnippet,
                            onSeekSnippet = viewModel::seekSnippet,
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    // Correction bottom sheet overlay
    selectedEvent?.let { event ->
        CorrectionBottomSheet(
            event = event,
            onDismiss = { selectedEvent = null },
            onSave = { newTimestampMs, newNote ->
                viewModel.updateEvent(event.id, newTimestampMs, newNote)
                selectedEvent = null
                scope.launch { snackbarHostState.showSnackbar("Event updated") }
            },
            onDelete = {
                deletedEvent = event
                viewModel.deleteEvent(event.id)
                selectedEvent = null
            },
        )
    }
}

// ── Date selector ──────────────────────────────────────────────────────────────

@Composable
internal fun DateSelectorRow(
    selectedDate: LocalDate,
    onDateSelected: (LocalDate) -> Unit,
) {
    val formatter = DateTimeFormatter.ofPattern("EEE, MMM d yyyy")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("date_selector"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        IconButton(onClick = { onDateSelected(selectedDate.minusDays(1)) }) {
            Icon(Icons.Filled.ArrowBack, contentDescription = "Previous day")
        }
        Text(
            text = selectedDate.format(formatter),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        IconButton(
            onClick = { onDateSelected(selectedDate.plusDays(1)) },
            enabled = selectedDate.isBefore(LocalDate.now()),
        ) {
            // Use a right-arrow approximation — material-icons-extended adds ChevronRight
            Text(text = ">", style = MaterialTheme.typography.titleMedium)
        }
    }
}

// ── Daily summary bar ──────────────────────────────────────────────────────────

@Composable
internal fun DailySummaryRow(summary: DailySummary) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("daily_summary"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${summary.coughCount} coughs",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text("·")
            Text(
                text = "${summary.throatClearCount} throat clears",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text("·")
            Text(
                text = "Total: ${summary.total}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

// ── Swipe-to-delete wrapper ────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SwipeToDeleteEventItem(
    event: CoughEvent,
    onDelete: () -> Unit,
    onClick: () -> Unit,
    playbackState: SnippetPlaybackState = SnippetPlaybackState.Idle,
    waveform: List<Float> = emptyList(),
    onLabelEvent: (String, EventLabel) -> Unit = { _, _ -> },
    onEventTypeChange: (String, EventType) -> Unit = { _, _ -> },
    onPlaySnippet: (String, String) -> Unit = { _, _ -> },
    onPauseSnippet: () -> Unit = {},
    onResumeSnippet: () -> Unit = {},
    onSeekSnippet: (Long) -> Unit = {},
    isProminent: Boolean = false,
    timeSinceLabel: String? = null,
) {
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart) {
                onDelete()
                true
            } else false
        },
        positionalThreshold = { totalDistance -> totalDistance * 0.4f },
    )

    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = true,
        backgroundContent = {
            val color by animateColorAsState(
                targetValue = when (dismissState.targetValue) {
                    SwipeToDismissBoxValue.EndToStart -> MaterialTheme.colorScheme.errorContainer
                    else -> Color.Transparent
                },
                label = "swipe_delete_bg",
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(color)
                    .padding(end = 16.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = "Delete event",
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        },
    ) {
        // Animate the background tint alpha: 0.3 when prominent, 0.0 when not
        val prominenceAlpha by animateFloatAsState(
            targetValue = if (isProminent) 0.30f else 0.0f,
            animationSpec = tween(durationMillis = 1500, easing = LinearEasing),
            label = "prominence_alpha",
        )

        // Animate the "Recent" badge alpha: 1.0 when prominent, 0.0 when not
        val badgeAlpha by animateFloatAsState(
            targetValue = if (isProminent) 1.0f else 0.0f,
            animationSpec = tween(durationMillis = 1000, easing = LinearEasing),
            label = "badge_alpha",
        )

        Surface(
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = prominenceAlpha),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                // "Recent" badge + time-since on same row, fades independently
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = if (badgeAlpha > 0.01f) 6.dp else 0.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (badgeAlpha > 0.01f) {
                        Text(
                            text = "Recent",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = badgeAlpha),
                            fontWeight = FontWeight.Bold,
                        )
                        if (timeSinceLabel != null) {
                            Text(
                                text = "· $timeSinceLabel",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = badgeAlpha),
                            )
                        }
                    }
                }
                EventItem(
                    event = event,
                    onClick = onClick,
                    playbackState = playbackState,
                    waveform = waveform,
                    onLabelEvent = onLabelEvent,
                    onEventTypeChange = onEventTypeChange,
                    onPlaySnippet = onPlaySnippet,
                    onPauseSnippet = onPauseSnippet,
                    onResumeSnippet = onResumeSnippet,
                    onSeekSnippet = onSeekSnippet,
                )
            }
        }
    }
}

// ── Event row ──────────────────────────────────────────────────────────────────

@Composable
fun EventItem(
    event: CoughEvent,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    playbackState: SnippetPlaybackState = SnippetPlaybackState.Idle,
    waveform: List<Float> = emptyList(),
    onLabelEvent: (String, EventLabel) -> Unit = { _, _ -> },
    onEventTypeChange: (String, EventType) -> Unit = { _, _ -> },
    onPlaySnippet: (String, String) -> Unit = { _, _ -> },
    onPauseSnippet: () -> Unit = {},
    onResumeSnippet: () -> Unit = {},
    onSeekSnippet: (Long) -> Unit = {},
) {
    val timeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    val time = Instant.ofEpochMilli(event.detectedAtEpochMs)
        .atZone(ZoneId.systemDefault())
        .format(timeFormatter)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("event_item_${event.id}"),
    ) {
        // ── Single compact row: time · type chip · spacer · label chips ────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = time,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.width(64.dp),
            )
            AssistChip(
                onClick = { onEventTypeChange(event.id, event.eventType.toggle()) },
                label = {
                    Text(
                        text = if (event.eventType == EventType.COUGH) "Cough" else "Throat Clr",
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
                modifier = Modifier.alpha(if (event.label == EventLabel.FALSE_POSITIVE) 0.38f else 1f),
            )
            Spacer(modifier = Modifier.weight(1f))
            if (!event.isDeleted) {
                if (event.label == EventLabel.FALSE_NEGATIVE) {
                    // Non-interactive badge — clearly distinct from the interactive TP/FP buttons
                    Text(
                        text = "Manual",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                                shape = RoundedCornerShape(50),
                            )
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                } else {
                    val isTP = event.label == EventLabel.TRUE_POSITIVE
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(50))
                            .background(if (isTP) TpBgColor else Color.Transparent)
                            .clickable { onLabelEvent(event.id, EventLabel.TRUE_POSITIVE) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = "Mark true positive",
                            tint = TpIconColor,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    val isFP = event.label == EventLabel.FALSE_POSITIVE
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(50))
                            .background(if (isFP) FpBgColor else Color.Transparent)
                            .clickable { onLabelEvent(event.id, EventLabel.FALSE_POSITIVE) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Mark false positive",
                            tint = FpIconColor,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }

        // ── Snippet playback controls (only when a snippet path exists) ────────
        if (event.snippetPath != null) {
            SnippetPlaybackRow(
                event = event,
                playbackState = playbackState,
                waveform = waveform,
                onPlaySnippet = onPlaySnippet,
                onPauseSnippet = onPauseSnippet,
                onResumeSnippet = onResumeSnippet,
                onSeekSnippet = onSeekSnippet,
            )
        }
    }
}

private val TpIconColor = Color(0xFF388E3C)   // green-700 — always applied
private val TpBgColor   = Color(0x22388E3C)   // green-700 at ~13% alpha — selected background
private val FpIconColor = Color(0xFFC62828)   // red-800 — always applied
private val FpBgColor   = Color(0x22C62828)   // red-800 at ~13% alpha — selected background

// ── Snippet playback row ───────────────────────────────────────────────────────

@Composable
private fun SnippetPlaybackRow(
    event: CoughEvent,
    playbackState: SnippetPlaybackState,
    waveform: List<Float> = emptyList(),
    onPlaySnippet: (String, String) -> Unit,
    onPauseSnippet: () -> Unit,
    onResumeSnippet: () -> Unit = {},
    onSeekSnippet: (Long) -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            when {
                playbackState is SnippetPlaybackState.Loading &&
                    playbackState.eventId == event.id -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(32.dp),
                        strokeWidth = 2.dp,
                    )
                }

                playbackState is SnippetPlaybackState.Playing &&
                    playbackState.eventId == event.id -> {
                    IconButton(
                        onClick = onPauseSnippet,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("pause_snippet_${event.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Pause,
                            contentDescription = "Pause",
                            modifier = Modifier.size(32.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                playbackState is SnippetPlaybackState.Paused &&
                    playbackState.eventId == event.id -> {
                    IconButton(
                        onClick = onResumeSnippet,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("play_snippet_${event.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = "Resume",
                            modifier = Modifier.size(32.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                playbackState is SnippetPlaybackState.Error &&
                    playbackState.eventId == event.id -> {
                    Text(
                        text = playbackState.message,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("snippet_error_${event.id}"),
                    )
                }

                else -> {
                    // Idle or playing/paused a different event
                    IconButton(
                        onClick = { onPlaySnippet(event.id, event.snippetPath!!) },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("play_snippet_${event.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = "Play",
                            modifier = Modifier.size(32.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            // Waveform / progress area
            val progressMs = when {
                playbackState is SnippetPlaybackState.Playing &&
                    playbackState.eventId == event.id -> playbackState.progressMs
                playbackState is SnippetPlaybackState.Paused &&
                    playbackState.eventId == event.id -> playbackState.progressMs
                else -> 0L
            }
            val durationMs = when {
                playbackState is SnippetPlaybackState.Playing &&
                    playbackState.eventId == event.id -> playbackState.durationMs
                playbackState is SnippetPlaybackState.Paused &&
                    playbackState.eventId == event.id -> playbackState.durationMs
                else -> 0L
            }

            if (waveform.isNotEmpty()) {
                val isPlaying = playbackState is SnippetPlaybackState.Playing &&
                    playbackState.eventId == event.id
                WaveformView(
                    bars = waveform,
                    progressMs = progressMs,
                    durationMs = durationMs,
                    isPlaying = isPlaying,
                    onSeek = onSeekSnippet,
                    modifier = Modifier.weight(1f),
                )
            } else if (playbackState is SnippetPlaybackState.Playing &&
                playbackState.eventId == event.id
            ) {
                val progress = if (playbackState.durationMs > 0L) {
                    (playbackState.progressMs.toFloat() / playbackState.durationMs.toFloat())
                        .coerceIn(0f, 1f)
                } else 0f
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

// ── Waveform canvas ────────────────────────────────────────────────────────────

@Composable
private fun WaveformView(
    bars: List<Float>,
    progressMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playedColor = MaterialTheme.colorScheme.primary
    val unplayedColor = MaterialTheme.colorScheme.surfaceVariant
    val progressFraction = if (durationMs > 0L) {
        (progressMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    // Only consume touch/drag gestures for scrubbing when audio is actively playing.
    // When idle the waveform is non-interactive so list scrolling works normally.
    val scrubModifier = if (isPlaying && durationMs > 0L) {
        Modifier.pointerInput(durationMs) {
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
        }
    } else Modifier

    Canvas(
        modifier = modifier
            .height(40.dp)
            .then(scrubModifier),
    ) {
        if (bars.isEmpty()) return@Canvas
        val numBars = bars.size
        val gap = 1.dp.toPx()
        val totalGaps = gap * (numBars - 1)
        val barWidth = ((size.width - totalGaps) / numBars).coerceAtLeast(1f)

        bars.forEachIndexed { i, amplitude ->
            val x = i * (barWidth + gap)
            val barHeight = (amplitude * size.height).coerceAtLeast(2.dp.toPx())
            val top = (size.height - barHeight) / 2f
            val barFraction = x / size.width
            drawRect(
                color = if (barFraction <= progressFraction) playedColor else unplayedColor,
                topLeft = Offset(x, top),
                size = Size(barWidth, barHeight),
            )
        }
    }
}
