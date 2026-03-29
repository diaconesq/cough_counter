package com.coughcounter.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.coughcounter.ui.navigation.AppNavigation
import com.coughcounter.ui.theme.CoughCounterTheme
import dagger.hilt.android.AndroidEntryPoint

/**
 * Main entry-point Activity.
 *
 * Hosts [AppNavigation] inside [CoughCounterTheme]. Hilt injection is active via
 * [@AndroidEntryPoint].
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CoughCounterTheme {
                AppNavigation()
            }
        }
    }
}
