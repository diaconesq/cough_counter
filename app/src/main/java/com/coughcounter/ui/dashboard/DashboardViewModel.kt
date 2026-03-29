package com.coughcounter.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.coughcounter.data.repository.CoughRepository
import com.coughcounter.domain.EventType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject

/** Stub monitoring state shown on the Dashboard. Will be wired to the real service in T8. */
enum class MonitoringStatus { ACTIVE, BLOCKED }

/**
 * ViewModel for the Dashboard screen.
 *
 * Observes today's COUGH and THROAT_CLEAR counts and exposes a stubbed [MonitoringStatus].
 * No android.* imports — only domain + java.time types.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val repository: CoughRepository,
) : ViewModel() {

    private val today: String
        get() = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

    /** COUGH count for today. */
    val coughCount: StateFlow<Int> = repository.getDailyCount(today, EventType.COUGH)
        .combine(MutableStateFlow(Unit)) { count, _ -> count?.count ?: 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** THROAT_CLEAR count for today. */
    val throatClearCount: StateFlow<Int> = repository.getDailyCount(today, EventType.THROAT_CLEAR)
        .combine(MutableStateFlow(Unit)) { count, _ -> count?.count ?: 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Combined total of both event types for today. */
    val total: StateFlow<Int> = combine(coughCount, throatClearCount) { c, t -> c + t }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Stubbed — will be replaced by a live MonitoringService binding in T8. */
    val monitoringStatus: StateFlow<MonitoringStatus> =
        MutableStateFlow(MonitoringStatus.ACTIVE)
}
