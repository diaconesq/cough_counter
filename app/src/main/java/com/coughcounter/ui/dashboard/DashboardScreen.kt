package com.coughcounter.ui.dashboard

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.coughcounter.monitoring.MonitoringForegroundService
import com.coughcounter.monitoring.MonitoringState

/**
 * Dashboard screen: today's cough + throat-clear counts, live monitoring status chip,
 * start/stop monitoring toggle, and entry point to the History screen.
 *
 * Monitoring state is sourced from [DashboardViewModel.monitoringState] which reflects the
 * real [com.coughcounter.monitoring.MonitoringController] / foreground service state.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel = hiltViewModel(),
    onNavigateToHistory: () -> Unit = {},
    onNavigateToBlockedDetail: () -> Unit = {},
    onNavigateToFnCapture: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
) {
    val coughCount by viewModel.coughCount.collectAsState()
    val throatClearCount by viewModel.throatClearCount.collectAsState()
    val total by viewModel.total.collectAsState()
    val monitoringState by viewModel.monitoringState.collectAsState()

    val context = LocalContext.current
    val isMonitoringActive = monitoringState is MonitoringState.Active

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cough Counter") },
                actions = {
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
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
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Live monitoring status chip
            MonitoringStatusChip(
                state = monitoringState,
                onBlockedClick = onNavigateToBlockedDetail,
            )

            // Start / Stop toggle
            MonitoringToggleButton(
                state = monitoringState,
                onStart = { viewModel.startMonitoring() },
                onStop = { viewModel.stopMonitoring() },
            )

            Spacer(Modifier.height(8.dp))

            // Today's counts card
            Text(
                text = "Today's Events",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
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
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("total_count"),
            )

            Spacer(Modifier.height(16.dp))

            Button(
                onClick = onNavigateToHistory,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("view_history_button"),
            ) {
                Text("View History")
            }
        }
    }
}

@Composable
private fun MonitoringStatusChip(
    state: MonitoringState,
    onBlockedClick: () -> Unit,
) {
    val isActive = state is MonitoringState.Active
    val isBlocked = state is MonitoringState.Blocked

    FilterChip(
        selected = isActive,
        onClick = { if (isBlocked) onBlockedClick() },
        label = {
            Text(
                when (state) {
                    is MonitoringState.Active  -> "Monitoring active"
                    is MonitoringState.Blocked -> "Monitoring blocked — tap to fix"
                    is MonitoringState.Stopped -> "Monitoring stopped"
                }
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = Color(0xFF2E7D32),   // green-800
            selectedLabelColor = Color.White,
            containerColor = if (isBlocked) Color(0xFFB71C1C) else MaterialTheme.colorScheme.surface,
            labelColor = if (isBlocked) Color.White else MaterialTheme.colorScheme.onSurface,
        ),
        modifier = Modifier.testTag("monitoring_status_chip"),
    )
}

@Composable
private fun MonitoringToggleButton(
    state: MonitoringState,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val isActive = state is MonitoringState.Active
    if (isActive) {
        OutlinedButton(
            onClick = onStop,
            modifier = Modifier
                .fillMaxWidth()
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
                .fillMaxWidth()
                .testTag("monitoring_toggle_button"),
        ) {
            Text("Start Monitoring")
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
            style = MaterialTheme.typography.displayMedium,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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

