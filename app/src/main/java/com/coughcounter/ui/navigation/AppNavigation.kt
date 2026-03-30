package com.coughcounter.ui.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.coughcounter.ui.dashboard.DashboardScreen
import com.coughcounter.ui.export.ExportScreen
import com.coughcounter.ui.fncapture.FnCaptureScreen
import com.coughcounter.ui.history.HistoryScreen
import com.coughcounter.ui.settings.SettingsScreen

private const val ROUTE_DASHBOARD = "dashboard"
private const val ROUTE_HISTORY = "history"
private const val ROUTE_FN_CAPTURE = "fn_capture"
private const val ROUTE_EXPORT = "export"
private const val ROUTE_SETTINGS = "settings"

/**
 * Root navigation graph.
 *
 * Routes:
 *  - "dashboard"  → [DashboardScreen] (start destination)
 *  - "history"    → [HistoryScreen] (back-navigates to dashboard)
 *  - "fn_capture" → [FnCaptureScreen] (false-negative capture; WAV path via ViewModel,
 *                    not as a nav argument)
 *  - "export"     → [ExportScreen] (accessible from the HistoryScreen overflow menu)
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
                onNavigateToSettings = { navController.navigate(ROUTE_SETTINGS) },
            )
        }
        composable(ROUTE_HISTORY) {
            HistoryScreen(
                onNavigateBack = { navController.popBackStack() },
                onNavigateToExport = { navController.navigate(ROUTE_EXPORT) },
            )
        }
        composable(ROUTE_FN_CAPTURE) {
            FnCaptureScreen(
                onNavigateBack = { navController.popBackStack() },
            )
        }
        composable(ROUTE_EXPORT) {
            ExportScreen(
                onNavigateBack = { navController.popBackStack() },
            )
        }
        composable(ROUTE_SETTINGS) {
            SettingsScreen(
                onNavigateBack = { navController.popBackStack() },
            )
        }
    }
}
