package com.coughcounter.ui.history

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.EventLabel
import com.coughcounter.domain.EventType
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
                        SwipeToDeleteEventItem(
                            event = event,
                            playbackState = playbackState,
                            onDelete = {
                                deletedEvent = event
                                viewModel.deleteEvent(event.id)
                            },
                            onClick = { selectedEvent = event },
                            onLabelEvent = viewModel::labelEvent,
                            onPlaySnippet = viewModel::playSnippet,
                            onPauseSnippet = viewModel::pauseSnippet,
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
private fun DateSelectorRow(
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
private fun DailySummaryRow(summary: DailySummary) {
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
private fun SwipeToDeleteEventItem(
    event: CoughEvent,
    onDelete: () -> Unit,
    onClick: () -> Unit,
    playbackState: SnippetPlaybackState = SnippetPlaybackState.Idle,
    onLabelEvent: (String, EventLabel) -> Unit = { _, _ -> },
    onPlaySnippet: (String, String) -> Unit = { _, _ -> },
    onPauseSnippet: () -> Unit = {},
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
        EventItem(
            event = event,
            onClick = onClick,
            playbackState = playbackState,
            onLabelEvent = onLabelEvent,
            onPlaySnippet = onPlaySnippet,
            onPauseSnippet = onPauseSnippet,
        )
    }
}

// ── Event row ──────────────────────────────────────────────────────────────────

@Composable
fun EventItem(
    event: CoughEvent,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    playbackState: SnippetPlaybackState = SnippetPlaybackState.Idle,
    onLabelEvent: (String, EventLabel) -> Unit = { _, _ -> },
    onPlaySnippet: (String, String) -> Unit = { _, _ -> },
    onPauseSnippet: () -> Unit = {},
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
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("event_item_${event.id}"),
    ) {
        // ── Existing content row ───────────────────────────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = time,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.width(72.dp),
            )
            AssistChip(
                onClick = {},
                label = {
                    Text(
                        text = if (event.eventType == EventType.COUGH) "COUGH" else "THROAT CLEAR",
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
            )
            if (!event.note.isNullOrBlank()) {
                Text(
                    text = event.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // ── Label chips (only for non-deleted events) ──────────────────────────
        if (!event.isDeleted) {
            LabelChipsRow(
                event = event,
                onLabelEvent = onLabelEvent,
            )
        }

        // ── Snippet playback controls (only when a snippet path exists) ────────
        if (event.snippetPath != null) {
            SnippetPlaybackRow(
                event = event,
                playbackState = playbackState,
                onPlaySnippet = onPlaySnippet,
                onPauseSnippet = onPauseSnippet,
            )
        }
    }
}

// ── Label chips row ────────────────────────────────────────────────────────────

private val TpSelectedContainerColor = Color(0xFF388E3C)   // green-700
private val TpSelectedLabelColor     = Color(0xFFFFFFFF)
private val FpSelectedContainerColor = Color(0xFFC62828)   // red-800
private val FpSelectedLabelColor     = Color(0xFFFFFFFF)

@Composable
private fun LabelChipsRow(
    event: CoughEvent,
    onLabelEvent: (String, EventLabel) -> Unit,
) {
    if (event.label == EventLabel.FALSE_NEGATIVE) {
        // Non-interactive FN badge
        Row(
            modifier = Modifier.padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AssistChip(
                onClick = {},
                label = {
                    Text(
                        text = "FN (manual)",
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
            )
        }
        return
    }

    Row(
        modifier = Modifier.padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val isTP = event.label == EventLabel.TRUE_POSITIVE
        FilterChip(
            selected = isTP,
            onClick = { onLabelEvent(event.id, EventLabel.TRUE_POSITIVE) },
            label = { Text("✓ True", style = MaterialTheme.typography.labelSmall) },
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = TpSelectedContainerColor,
                selectedLabelColor = TpSelectedLabelColor,
            ),
        )

        val isFP = event.label == EventLabel.FALSE_POSITIVE
        FilterChip(
            selected = isFP,
            onClick = { onLabelEvent(event.id, EventLabel.FALSE_POSITIVE) },
            label = { Text("✗ False", style = MaterialTheme.typography.labelSmall) },
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = FpSelectedContainerColor,
                selectedLabelColor = FpSelectedLabelColor,
            ),
        )
    }
}

// ── Snippet playback row ───────────────────────────────────────────────────────

@Composable
private fun SnippetPlaybackRow(
    event: CoughEvent,
    playbackState: SnippetPlaybackState,
    onPlaySnippet: (String, String) -> Unit,
    onPauseSnippet: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            playbackState is SnippetPlaybackState.Loading &&
                playbackState.eventId == event.id -> {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                )
            }

            playbackState is SnippetPlaybackState.Playing &&
                playbackState.eventId == event.id -> {
                TextButton(
                    onClick = onPauseSnippet,
                    modifier = Modifier.testTag("pause_snippet_${event.id}"),
                ) {
                    Text("⏸ Pause", style = MaterialTheme.typography.labelMedium)
                }
                val progress = if (playbackState.durationMs > 0L) {
                    (playbackState.progressMs.toFloat() / playbackState.durationMs.toFloat())
                        .coerceIn(0f, 1f)
                } else 0f
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.weight(1f),
                )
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
                // Idle, Paused (any event), Playing a different event
                TextButton(
                    onClick = { onPlaySnippet(event.id, event.snippetPath!!) },
                    modifier = Modifier.testTag("play_snippet_${event.id}"),
                ) {
                    Text("▶ Play", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
