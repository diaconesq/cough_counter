package com.coughcounter.ui

import android.content.Context
import android.content.SharedPreferences
import com.coughcounter.monitoring.MonitoringController
import com.coughcounter.monitoring.di.MonitoringModule
import dagger.Module
import dagger.Provides
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Hilt test module that replaces [MonitoringModule] for all instrumented tests.
 *
 * Provides a single [FakeMonitoringController] instance shared between test classes and any
 * [androidx.lifecycle.ViewModel] under test. Tests access the fake via
 * [TestMonitoringModule.fakeMonitoringController] to inspect or control monitoring state.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [MonitoringModule::class],
)
object TestMonitoringModule {

    /**
     * Shared fake instance. Tests must call [FakeMonitoringController.reset] in @Before to
     * isolate state across test methods.
     */
    val fakeMonitoringController: FakeMonitoringController = FakeMonitoringController()

    @Provides
    @Singleton
    fun provideMonitoringController(): MonitoringController = fakeMonitoringController

    @Provides
    @Singleton
    fun provideMonitoringPrefs(
        @ApplicationContext context: Context,
    ): SharedPreferences =
        context.getSharedPreferences("test_monitoring_prefs", Context.MODE_PRIVATE)
}
