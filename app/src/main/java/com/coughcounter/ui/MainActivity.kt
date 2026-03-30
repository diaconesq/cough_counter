package com.coughcounter.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.coughcounter.ui.navigation.AppNavigation
import com.coughcounter.ui.theme.CoughCounterTheme
import dagger.hilt.android.AndroidEntryPoint

/**
 * Main entry-point Activity.
 *
 * Hosts [AppNavigation] inside [CoughCounterTheme]. Hilt injection is active via
 * [@AndroidEntryPoint].
 *
 * Requests RECORD_AUDIO (and POST_NOTIFICATIONS on API 33+) on first composition so that
 * permissions are granted before the user starts monitoring. This prevents the
 * SecurityException crash on Android 14+ where starting a foreground service with
 * FOREGROUND_SERVICE_TYPE_MICROPHONE requires RECORD_AUDIO to be granted.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dark status bar icons so the clock/battery are visible on our light theme background
        WindowCompat.getInsetsController(window, window.decorView)
            .isAppearanceLightStatusBars = true
        setContent {
            CoughCounterTheme {
                RequestMonitoringPermissionsOnFirstLaunch()
                AppNavigation()
            }
        }
    }
}

/**
 * Requests RECORD_AUDIO and (on API 33+) POST_NOTIFICATIONS on the first composition if any
 * of those permissions are not yet granted.
 *
 * The launcher result is intentionally unhandled here: the monitoring service performs its own
 * permission checks when started and shows a blocked-state notification if the user denies.
 * The purpose of requesting here is to surface the system permission dialog early so normal
 * flow always has the permissions in place before the service is started.
 */
@Composable
private fun RequestMonitoringPermissionsOnFirstLaunch() {
    val context = LocalContext.current
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
        onResult = { /* results handled; service checks permissions when started */ },
    )

    LaunchedEffect(Unit) {
        val permissions = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val anyDenied = permissions.any { perm ->
            ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
        }
        if (anyDenied) {
            launcher.launch(permissions.toTypedArray())
        }
    }
}
