package com.coughcounter.ui.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel

/**
 * Dashboard screen: today's cough + throat-clear counts, monitoring status chip,
 * and entry point to the History screen.
 *
 * Monitoring status is stubbed (ACTIVE) until T8 wires the real foreground service.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel = hiltViewModel(),
    onNavigateToHistory: () -> Unit = {},
) {
    val coughCount by viewModel.coughCount.collectAsState()
    val throatClearCount by viewModel.throatClearCount.collectAsState()
    val total by viewModel.total.collectAsState()
    val monitoringStatus by viewModel.monitoringStatus.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Cough Counter") })
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Monitoring status chip
            MonitoringStatusChip(status = monitoringStatus)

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
private fun MonitoringStatusChip(status: MonitoringStatus) {
    val isActive = status == MonitoringStatus.ACTIVE
    FilterChip(
        selected = isActive,
        onClick = {},
        label = { Text(if (isActive) "ACTIVE" else "BLOCKED") },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
        modifier = Modifier.testTag("monitoring_status_chip"),
    )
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
