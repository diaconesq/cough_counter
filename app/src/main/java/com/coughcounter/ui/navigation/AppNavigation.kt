package com.coughcounter.ui.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.coughcounter.ui.dashboard.DashboardScreen
import com.coughcounter.ui.export.ExportScreen
import com.coughcounter.ui.settings.SettingsScreen

private const val ROUTE_DASHBOARD = "dashboard"
private const val ROUTE_EXPORT = "export"
private const val ROUTE_SETTINGS = "settings"

/**
 * Root navigation graph.
 *
 * Routes:
 *  - "dashboard" → [DashboardScreen] (start destination; includes embedded history)
 *  - "export"    → [ExportScreen] (accessible from the dashboard overflow menu)
 *  - "settings"  → [SettingsScreen]
 *
 * FN capture is a [com.coughcounter.ui.fncapture.FnCaptureSheet] bottom sheet shown inside
 * [DashboardScreen] — not a separate route.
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
                onNavigateToSettings = { navController.navigate(ROUTE_SETTINGS) },
                onNavigateToExport = { navController.navigate(ROUTE_EXPORT) },
            )
        }
        composable(ROUTE_EXPORT) {
            ExportScreen(onNavigateBack = { navController.popBackStack() })
        }
        composable(ROUTE_SETTINGS) {
            SettingsScreen(onNavigateBack = { navController.popBackStack() })
        }
    }
}
