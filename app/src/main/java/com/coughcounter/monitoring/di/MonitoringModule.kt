package com.coughcounter.monitoring.di

import android.content.Context
import android.content.SharedPreferences
import com.coughcounter.monitoring.MonitoringController
import com.coughcounter.monitoring.MonitoringControllerImpl
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt module for the monitoring layer.
 *
 * Provides:
 *  - [MonitoringController] → [MonitoringControllerImpl] (singleton)
 *  - [SharedPreferences] for the monitoring preference file (singleton)
 *
 * [MonitoringStateHolder] and [com.coughcounter.notification.MonitoringNotificationManager] are
 * annotated with [@Singleton] and [@Inject] directly, so they are auto-provided by Hilt.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class MonitoringModule {

    @Binds
    @Singleton
    abstract fun bindMonitoringController(
        impl: MonitoringControllerImpl,
    ): MonitoringController

    companion object {

        @Provides
        @Singleton
        fun provideMonitoringPrefs(
            @ApplicationContext context: Context,
        ): SharedPreferences =
            context.getSharedPreferences(
                MonitoringPrefsKey.PREF_FILE,
                Context.MODE_PRIVATE,
            )
    }
}

/** Preference file name constants shared across the monitoring layer. */
object MonitoringPrefsKey {
    const val PREF_FILE = "monitoring_prefs"
}
