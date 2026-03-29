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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import com.coughcounter.data.model.CoughEvent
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
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    viewModel: HistoryViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit = {},
) {
    val selectedDate by viewModel.selectedDate.collectAsState()
    val events by viewModel.events.collectAsState()
    val summary by viewModel.dailySummary.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var deletedEvent by remember { mutableStateOf<CoughEvent?>(null) }
    var selectedEvent by remember { mutableStateOf<CoughEvent?>(null) }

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
                            onDelete = {
                                deletedEvent = event
                                viewModel.deleteEvent(event.id)
                            },
                            onClick = { selectedEvent = event },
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
        EventItem(event = event, onClick = onClick)
    }
}

// ── Event row ──────────────────────────────────────────────────────────────────

@Composable
fun EventItem(
    event: CoughEvent,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val timeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    val time = Instant.ofEpochMilli(event.detectedAtEpochMs)
        .atZone(ZoneId.systemDefault())
        .format(timeFormatter)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("event_item_${event.id}"),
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
}
