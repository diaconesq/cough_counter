package com.coughcounter.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import dagger.hilt.android.AndroidEntryPoint

/**
 * Main entry-point Activity.
 *
 * Annotated with @AndroidEntryPoint so Hilt can inject dependencies into this Activity.
 * Full UI implementation is deferred to Wave 2 (T7).
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            // Placeholder — full Compose UI implemented in T7
            Text(text = "Cough Counter")
        }
    }
}
