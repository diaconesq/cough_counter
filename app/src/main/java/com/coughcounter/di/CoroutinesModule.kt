package com.coughcounter.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import javax.inject.Qualifier
import javax.inject.Singleton

/**
 * Hilt qualifier for the IO coroutine dispatcher.
 *
 * Inject this in ViewModels and Repository implementations that perform disk or network
 * operations so that tests can substitute a [kotlinx.coroutines.test.TestCoroutineDispatcher].
 */
@Retention(AnnotationRetention.BINARY)
@Qualifier
annotation class IoDispatcher

/**
 * Provides application-scoped coroutine dispatchers so they can be injected and swapped in tests.
 */
@Module
@InstallIn(SingletonComponent::class)
object CoroutinesModule {

    @Provides
    @Singleton
    @IoDispatcher
    fun provideIoDispatcher(): CoroutineDispatcher = Dispatchers.IO
}
