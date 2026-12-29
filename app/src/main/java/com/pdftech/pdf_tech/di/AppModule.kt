package com.pdftech.pdf_tech.di

import android.content.Context
import android.util.Log
import com.pdftech.pdf_tech.core.AppScope
import com.pdftech.pdf_tech.core.ComputeDispatcher
import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.data.work.WorkFolders
import com.pdftech.pdf_tech.engine.client.Engine
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Singleton

/** Ce que l'appli a en un seul exemplaire, dans son processus principal seulement (R-02). */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @IoDispatcher
    fun io(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @ComputeDispatcher
    fun compute(): CoroutineDispatcher = Dispatchers.Default

    /** Une exception que rien n'a prise ne finit que son travail : sans gestionnaire, elle tuerait l'appli entière. */
    @Provides
    @Singleton
    @AppScope
    fun appScope(): CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, error ->
            // La classe seulement : un message porterait un nom de fichier (R-25).
            Log.e("AppScope", "travail interrompu : ${error.javaClass.name}")
        },
    )

    @Provides
    @Singleton
    fun workFolders(
        @ApplicationContext context: Context,
        gate: StartupGate,
        @IoDispatcher io: CoroutineDispatcher,
        @AppScope scope: CoroutineScope,
    ): WorkFolders = WorkFolders(context, gate, io, scope, Engine.ABANDONED_JOB_MILLIS)

    @Provides
    @Singleton
    fun engine(
        @ApplicationContext context: Context,
        @IoDispatcher io: CoroutineDispatcher,
        @AppScope scope: CoroutineScope,
    ): Engine = Engine.create(context, io, scope)
}
