package com.coughcounter.data.di

import android.content.Context
import androidx.room.Room
import com.coughcounter.data.db.CoughCounterDatabase
import com.coughcounter.data.db.CoughEventDao
import com.coughcounter.data.db.DailyCountDao
import com.coughcounter.data.repository.CoughRepository
import com.coughcounter.data.repository.CoughRepositoryImpl
import com.coughcounter.data.repository.DatabaseTransactionRunner
import com.coughcounter.data.repository.TransactionRunner
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt module that provides all data-layer singletons:
 * - [CoughCounterDatabase] (Room)
 * - [CoughEventDao], [DailyCountDao]
 * - [TransactionRunner] → [DatabaseTransactionRunner]
 * - [CoughRepository] → [CoughRepositoryImpl]
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class DataModule {

    @Binds
    @Singleton
    abstract fun bindCoughRepository(impl: CoughRepositoryImpl): CoughRepository

    @Binds
    @Singleton
    abstract fun bindTransactionRunner(impl: DatabaseTransactionRunner): TransactionRunner

    companion object {

        @Provides
        @Singleton
        fun provideDatabase(@ApplicationContext context: Context): CoughCounterDatabase =
            Room.databaseBuilder(
                context,
                CoughCounterDatabase::class.java,
                "cough_counter.db",
            )
                .addMigrations(CoughCounterDatabase.MIGRATION_1_2, CoughCounterDatabase.MIGRATION_2_3)
                .build()

        @Provides
        fun provideCoughEventDao(db: CoughCounterDatabase): CoughEventDao =
            db.coughEventDao()

        @Provides
        fun provideDailyCountDao(db: CoughCounterDatabase): DailyCountDao =
            db.dailyCountDao()
    }
}
