package com.coughcounter.ui

import com.coughcounter.data.di.DataModule
import com.coughcounter.data.repository.CoughRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Hilt test module that replaces [DataModule] for all instrumented tests.
 *
 * Provides a single [FakeCoughRepository] instance shared between the test class
 * and any [androidx.lifecycle.ViewModel] under test. Tests access the fake via
 * [TestDataModule.fakeCoughRepository] to seed data and inspect calls.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [DataModule::class],
)
object TestDataModule {

    /**
     * Shared fake instance. Tests must call [FakeCoughRepository.reset] in @Before to isolate
     * state across test methods since the singleton lives for the duration of the test run.
     */
    val fakeCoughRepository: FakeCoughRepository = FakeCoughRepository()

    @Provides
    @Singleton
    fun provideCoughRepository(): CoughRepository = fakeCoughRepository
}
