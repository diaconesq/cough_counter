package com.coughcounter.ui.history

/**
 * Aggregated counts for a single calendar day, derived by combining the per-type
 * [com.coughcounter.data.model.DailyCount] rows exposed by [com.coughcounter.data.repository.CoughRepository].
 */
data class DailySummary(
    val coughCount: Int,
    val throatClearCount: Int,
) {
    val total: Int get() = coughCount + throatClearCount
}
