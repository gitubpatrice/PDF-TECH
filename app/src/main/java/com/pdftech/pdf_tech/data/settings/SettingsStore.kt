package com.pdftech.pdf_tech.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.pdftech.pdf_tech.core.AppScope
import com.pdftech.pdf_tech.core.loadOrFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/** Les réglages de l'appli. */
@Singleton
class SettingsStore @Inject constructor(private val data: DataStore<Preferences>, @AppScope scope: CoroutineScope) {
    /** Nul tant qu'ils ne sont pas lus, et pour toute cette vie de l'appli si le disque les refuse. */
    val settings: StateFlow<AppSettings?> = data.data.map(SettingsEntries::of).stateIn(scope, SharingStarted.Eagerly, null)

    /** Le thème devient [theme]. Faux si le disque le refuse. */
    suspend fun choose(theme: ThemeChoice): Boolean = write { SettingsEntries.put(it, theme) }

    /** L'accès à tous les fichiers s'allume, ou s'éteint. Faux si le disque le refuse. */
    suspend fun chooseFullStorage(isOn: Boolean): Boolean = write { SettingsEntries.put(it, fullStorage = isOn) }

    /** Attend que [settings] montre ce qui est écrit à cet instant. Lève si le disque refuse la lecture. */
    suspend fun awaitWritten() {
        val written = SettingsEntries.of(data.data.first())
        settings.first { it == written }
    }

    private suspend fun write(edit: (MutablePreferences) -> Unit): Boolean = loadOrFailure {
        data.edit { edit(it) }
    }.isSuccess
}
