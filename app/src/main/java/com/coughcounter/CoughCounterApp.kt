package com.coughcounter

import dagger.hilt.android.HiltAndroidApp
import android.app.Application

/**
 * Application entry point.
 *
 * Annotated with @HiltAndroidApp to trigger Hilt's code generation and initialise the
 * dependency injection graph for the entire application.
 */
@HiltAndroidApp
class CoughCounterApp : Application()
