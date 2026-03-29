package com.coughcounter

import androidx.activity.ComponentActivity
import dagger.hilt.android.AndroidEntryPoint

/**
 * Minimal Hilt-enabled activity used as the host for Compose instrumented tests.
 *
 * Using a local activity instead of the library-provided [dagger.hilt.android.testing.HiltTestActivity]
 * avoids a version-dependent dependency on that class, which is not present in all
 * hilt-android-testing releases.
 */
@AndroidEntryPoint
class TestActivity : ComponentActivity()
