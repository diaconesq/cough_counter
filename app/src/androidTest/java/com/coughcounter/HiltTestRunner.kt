package com.coughcounter

import android.app.Application
import android.content.Context
import androidx.test.runner.AndroidJUnitRunner
import dagger.hilt.android.testing.HiltTestApplication

/**
 * Custom instrumentation test runner that swaps in [HiltTestApplication] so that
 * [@HiltAndroidTest][dagger.hilt.android.testing.HiltAndroidTest]-annotated tests can use
 * the Hilt dependency injection graph with test modules.
 *
 * Registered in app/build.gradle.kts as the [testInstrumentationRunner].
 */
class HiltTestRunner : AndroidJUnitRunner() {
    override fun newApplication(
        classLoader: ClassLoader?,
        className: String?,
        context: Context?,
    ): Application = super.newApplication(
        classLoader,
        HiltTestApplication::class.java.name,
        context,
    )
}
