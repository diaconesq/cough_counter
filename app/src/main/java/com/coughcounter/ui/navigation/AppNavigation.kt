package com.coughcounter.ui.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.coughcounter.ui.dashboard.DashboardScreen
import com.coughcounter.ui.fncapture.FnCaptureScreen
import com.coughcounter.ui.history.HistoryScreen

private const val ROUTE_DASHBOARD = "dashboard"
private const val ROUTE_HISTORY = "history"
private const val ROUTE_FN_CAPTURE = "fn_capture"

/**
 * Root navigation graph.
 *
 * Routes:
 *  - "dashboard"  → [DashboardScreen] (start destination)
 *  - "history"    → [HistoryScreen] (back-navigates to dashboard)
 *  - "fn_capture" → [FnCaptureScreen] (false-negative capture; WAV path via ViewModel,
 *                    not as a nav argument)
 *
 * The Correction bottom sheet is a composable overlay inside [HistoryScreen], not a route.
 */
@Composable
fun AppNavigation() {
    val navController = rememberNavController()

    NavHost(
        navController = navController,
        startDestination = ROUTE_DASHBOARD,
    ) {
        composable(ROUTE_DASHBOARD) {
            DashboardScreen(
                onNavigateToHistory = { navController.navigate(ROUTE_HISTORY) },
                onNavigateToFnCapture = { navController.navigate(ROUTE_FN_CAPTURE) },
            )
        }
        composable(ROUTE_HISTORY) {
            HistoryScreen(
                onNavigateBack = { navController.popBackStack() },
            )
        }
        composable(ROUTE_FN_CAPTURE) {
            FnCaptureScreen(
                onNavigateBack = { navController.popBackStack() },
            )
        }
    }
}
