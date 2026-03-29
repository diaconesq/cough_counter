package com.coughcounter

import android.app.KeyguardManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import dagger.hilt.android.AndroidEntryPoint

/**
 * Minimal Hilt-enabled activity used as the host for Compose instrumented tests.
 *
 * Using a local activity instead of the library-provided [dagger.hilt.android.testing.HiltTestActivity]
 * avoids a version-dependent dependency on that class, which is not present in all
 * hilt-android-testing releases.
 *
 * The `setShowWhenLocked` / `setTurnScreenOn` calls (API 27+) keep this activity in the
 * RESUMED state even when the device's keyguard is active, which prevents the
 * "No compose hierarchies found" failure that occurs when the lock-screen pauses the
 * activity before `composeTestRule.setContent {}` runs.
 */
@AndroidEntryPoint
class TestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Must be called before super.onCreate() to take effect.
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        super.onCreate(savedInstanceState)
        // Request keyguard dismissal so the compose hierarchy is fully visible.
        getSystemService(KeyguardManager::class.java)
            .requestDismissKeyguard(this, null)
        // Belt-and-suspenders: keep screen on for the lifetime of this activity.
        @Suppress("DEPRECATION")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}
