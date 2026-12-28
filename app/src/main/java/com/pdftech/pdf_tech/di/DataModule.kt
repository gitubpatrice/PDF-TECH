package com.pdftech.pdf_tech.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.pdftech.pdf_tech.core.IoDispatcher
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import javax.inject.Singleton

/** Ce que l'appli garde d'elle-même : un seul fichier, donc une seule écriture à la fois (D-065, A1). */
@Module
@InstallIn(SingletonComponent::class)
object DataModule {
    /** Un fichier abîmé repart à vide : aucun réglage ne vaut une appli qui ne s'ouvre plus. */
    @Provides
    @Singleton
    fun data(@ApplicationContext context: Context, @IoDispatcher io: CoroutineDispatcher): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            scope = CoroutineScope(SupervisorJob() + io),
            produceFile = { context.preferencesDataStoreFile("app") },
        )
}
