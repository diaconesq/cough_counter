package com.coughcounter.ui.dashboard

import android.content.Context
import android.content.Intent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.EventLabel
import com.coughcounter.domain.EventType
import com.coughcounter.domain.toggle
import com.coughcounter.monitoring.MonitoringForegroundService
import com.coughcounter.monitoring.MonitoringState
import com.coughcounter.ui.about.AboutDialog
import com.coughcounter.ui.history.DailySummary
import com.coughcounter.ui.history.DateSelectorRow
import com.coughcounter.ui.history.DailySummaryRow
import com.coughcounter.ui.history.HistoryViewModel
import com.coughcounter.ui.history.SnippetPlaybackState
import com.coughcounter.ui.history.SwipeToDeleteEventItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Dashboard screen: today's cough + throat-clear counts, live monitoring status chip,
 * start/stop monitoring toggle, and embedded history list.
 *
 * Monitoring state is sourced from [DashboardViewModel.monitoringState] which reflects the
 * real [com.coughcounter.monitoring.MonitoringController] / foreground service state.
 * History is sourced from [HistoryViewModel].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    dashboardViewModel: DashboardViewModel = hiltViewModel(),
    historyViewModel: HistoryViewModel = hiltViewModel(),
    onNavigateToFnCapture: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    onNavigateToExport: () -> Unit = {},
) {
    // Dashboard state
    val coughCount by dashboardViewModel.coughCount.collectAsState()
    val throatClearCount by dashboardViewModel.throatClearCount.collectAsState()
    val total by dashboardViewModel.total.collectAsState()
    val monitoringState by dashboardViewModel.monitoringState.collectAsState()

    // History state
    val selectedDate by historyViewModel.selectedDate.collectAsStateWithLifecycle()
    val events by historyViewModel.events.collectAsStateWithLifecycle()
    val summary by historyViewModel.dailySummary.collectAsStateWithLifecycle()
    val playbackState by historyViewModel.snippetPlaybackState.collectAsStateWithLifecycle()
    val waveforms by historyViewModel.snippetWaveforms.collectAsStateWithLifecycle()

    // Live ticker for "time since" label on most recent event
    var currentTimeMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val mostRecentEvent = events.maxByOrNull { it.detectedAtEpochMs }
    val mostRecentIsRecent = mostRecentEvent != null &&
        (currentTimeMs - mostRecentEvent.detectedAtEpochMs) < 3 * 60 * 1000L

    LaunchedEffect(mostRecentEvent?.id) {
        while (true) {
            delay(1_000L)
            currentTimeMs = System.currentTimeMillis()
            // Stop ticking once the event is no longer "recent"
            if (mostRecentEvent == null ||
                System.currentTimeMillis() - mostRecentEvent.detectedAtEpochMs >= 3 * 60 * 1000L
            ) break
        }
    }

    val context = LocalContext.current
    val isMonitoringActive = monitoringState is MonitoringState.Active
    val snackbarHostState = remember { SnackbarHostState() }

    var deletedEvent by remember { mutableStateOf<CoughEvent?>(null) }
    var overflowMenuExpanded by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { historyViewModel.stopSnippet() }
    }

    // Undo-delete snackbar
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
            historyViewModel.undoDelete(event)
        }
        job.cancel()
        deletedEvent = null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cough Counter") },
                actions = {
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                    IconButton(
                        onClick = { overflowMenuExpanded = true },
                        modifier = Modifier.testTag("dashboard_overflow_menu"),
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
                            modifier = Modifier.testTag("menu_export"),
                        )
                        DropdownMenuItem(
                            text = { Text("About") },
                            onClick = {
                                overflowMenuExpanded = false
                                showAboutDialog = true
                            },
                            modifier = Modifier.testTag("menu_about"),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            if (isMonitoringActive) {
                ExtendedFloatingActionButton(
                    onClick = {
                        sendCaptureMissedCoughIntent(context)
                        onNavigateToFnCapture()
                    },
                    modifier = Modifier.testTag("fab_i_just_coughed"),
                ) {
                    Text("I Just Coughed")
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // ── Compact top section ──────────────────────────────────────────
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MonitoringRow(
                    state = monitoringState,
                    onStart = { dashboardViewModel.startMonitoring() },
                    onStop = { dashboardViewModel.stopMonitoring() },
                )
                Text(
                    text = "Today's Events",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    CountCard(
                        label = "Coughs",
                        count = coughCount,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("cough_count"),
                    )
                    CountCard(
                        label = "Throat Clears",
                        count = throatClearCount,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("throat_clear_count"),
                    )
                }
                Text(
                    text = "Total: $total",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("total_count"),
                )
            }

            HorizontalDivider()

            // ── History section — fills remaining space ───────────────────────
            DateSelectorRow(
                selectedDate = selectedDate,
                onDateSelected = historyViewModel::selectDate,
            )
            DailySummaryRow(summary = summary)
            HorizontalDivider()

            if (events.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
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
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("events_list"),
                ) {
                    items(events, key = { it.id }) { event ->
                        val isProminent = mostRecentIsRecent && event.id == mostRecentEvent?.id
                        val agoLabel = if (isProminent) timeSinceLabel(event.detectedAtEpochMs, currentTimeMs) else null
                        SwipeToDeleteEventItem(
                            event = event,
                            playbackState = playbackState,
                            waveform = waveforms[event.id] ?: emptyList(),
                            onDelete = {
                                deletedEvent = event
                                historyViewModel.deleteEvent(event.id)
                            },
                            onClick = {},
                            onLabelEvent = historyViewModel::labelEvent,
                            onEventTypeChange = historyViewModel::updateEventType,
                            onPlaySnippet = historyViewModel::playSnippet,
                            onPauseSnippet = historyViewModel::pauseSnippet,
                            onResumeSnippet = historyViewModel::resumeSnippet,
                            onSeekSnippet = historyViewModel::seekSnippet,
                            isProminent = isProminent,
                            timeSinceLabel = agoLabel,
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    if (showAboutDialog) {
        AboutDialog(onDismiss = { showAboutDialog = false })
    }
}

@Composable
private fun MonitoringRow(
    state: MonitoringState,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val isActive = state is MonitoringState.Active

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Status icon: red disc when active, gray pause when stopped/blocked
        Icon(
            imageVector = if (isActive) Icons.Filled.FiberManualRecord else Icons.Filled.Pause,
            contentDescription = if (isActive) "Monitoring active" else "Monitoring paused",
            tint = if (isActive) Color(0xFFE53935) else Color(0xFF9E9E9E),
            modifier = Modifier.size(20.dp),
        )

        // Start / Stop button — takes remaining space
        if (isActive) {
            OutlinedButton(
                onClick = onStop,
                modifier = Modifier
                    .weight(1f)
                    .testTag("monitoring_toggle_button"),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) {
                Text("Stop Monitoring")
            }
        } else {
            Button(
                onClick = onStart,
                modifier = Modifier
                    .weight(1f)
                    .testTag("monitoring_toggle_button"),
            ) {
                Text("Start Monitoring")
            }
        }
    }
}

@Composable
private fun CountCard(
    label: String,
    count: Int,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun timeSinceLabel(detectedAtMs: Long, nowMs: Long): String? {
    val diffMs = nowMs - detectedAtMs
    if (diffMs >= 3 * 60 * 1000L || diffMs < 0L) return null
    val totalSecs = (diffMs / 1000L).coerceAtLeast(0L)
    return if (totalSecs < 60L) {
        "${totalSecs}s ago"
    } else {
        val m = totalSecs / 60L
        val s = totalSecs % 60L
        "${m}m ${s}s ago"
    }
}

/**
 * Sends [MonitoringForegroundService.ACTION_CAPTURE_MISSED_COUGH] to the foreground service,
 * which will write the last 30 seconds of audio to a WAV file and emit the path via
 * [com.coughcounter.monitoring.MissedCoughSignal].
 */
private fun sendCaptureMissedCoughIntent(context: Context) {
    val intent = Intent(context, MonitoringForegroundService::class.java).apply {
        action = MonitoringForegroundService.ACTION_CAPTURE_MISSED_COUGH
    }
    context.startService(intent)
}

