package com.coughcounter.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.coughcounter.data.repository.CoughRepository
import com.coughcounter.domain.EventType
import com.coughcounter.monitoring.AppPreferences
import com.coughcounter.monitoring.MonitoringController
import com.coughcounter.monitoring.MonitoringState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject

/**
 * ViewModel for the Dashboard screen.
 *
 * Observes today's COUGH and THROAT_CLEAR counts via a [MutableStateFlow<LocalDate>] that is
 * refreshed at midnight so stale counts are never shown after a day boundary (Wave 4 fix).
 *
 * Exposes [monitoringState] from the live [MonitoringController] so the UI reflects the real
 * foreground service state.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val repository: CoughRepository,
    private val monitoringController: MonitoringController,
    private val appPreferences: AppPreferences,
) : ViewModel() {

    // -----------------------------------------------------------------------
    // Midnight-staleness fix: MutableStateFlow<LocalDate> updated at midnight
    // -----------------------------------------------------------------------

    private val _today = MutableStateFlow(LocalDate.now())

    init {
        // Auto-start monitoring on first ever launch
        if (!appPreferences.hasAutoStarted) {
            appPreferences.hasAutoStarted = true
            monitoringController.startMonitoring()
        }

        viewModelScope.launch {
            while (isActive) {
                val now = LocalDate.now()
                val tomorrowMidnight = now.plusDays(1)
                    .atStartOfDay(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
                val delayMs = tomorrowMidnight - System.currentTimeMillis()
                delay(delayMs.coerceAtLeast(1L))
                _today.value = LocalDate.now()
            }
        }
    }

    private val todayString: StateFlow<String> = _today
        .map { it.format(DateTimeFormatter.ISO_LOCAL_DATE) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE))

    // -----------------------------------------------------------------------
    // Daily count flows — re-subscribed whenever the date changes
    // -----------------------------------------------------------------------

    /** COUGH count for today. */
    val coughCount: StateFlow<Int> = todayString
        .flatMapLatest { date -> repository.getDailyCount(date, EventType.COUGH) }
        .map { it?.count ?: 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** THROAT_CLEAR count for today. */
    val throatClearCount: StateFlow<Int> = todayString
        .flatMapLatest { date -> repository.getDailyCount(date, EventType.THROAT_CLEAR) }
        .map { it?.count ?: 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Combined total of both event types for today. */
    val total: StateFlow<Int> = todayString
        .flatMapLatest { date -> repository.getTotalDailyCount(date) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    // -----------------------------------------------------------------------
    // Monitoring state — live from the real foreground service
    // -----------------------------------------------------------------------

    /** Live [MonitoringState] from [MonitoringController]. */
    val monitoringState: StateFlow<MonitoringState> =
        monitoringController.observeMonitoringState()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MonitoringState.Stopped)

    // -----------------------------------------------------------------------
    // Monitoring actions
    // -----------------------------------------------------------------------

    fun startMonitoring() {
        monitoringController.startMonitoring()
    }

    fun stopMonitoring() {
        monitoringController.stopMonitoring()
    }
}

