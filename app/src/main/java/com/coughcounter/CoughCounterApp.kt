package com.coughcounter

import dagger.hilt.android.HiltAndroidApp
import android.app.Application
import com.coughcounter.data.audio.SnippetRetentionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Application entry point.
 *
 * Annotated with @HiltAndroidApp to trigger Hilt's code generation and initialise the
 * dependency injection graph for the entire application.
 *
 * On startup, a background prune is launched to enforce the 7-day / 500-clip retention policy.
 */
@HiltAndroidApp
class CoughCounterApp : Application() {

    @Inject
    lateinit var retentionManager: SnippetRetentionManager

    override fun onCreate() {
        super.onCreate()
        // Run full retention prune once on app startup in a fire-and-forget background coroutine.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            retentionManager.prune()
        }
    }
}
