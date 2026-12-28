package com.pdftech.pdf_tech.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** Les réglages montrés à l'écran, et le moment où ils le sont (D-065, E3). */
class SettingsStoreTest {
    private val data = object : DataStore<Preferences> {
        override val data = MutableStateFlow<Preferences>(mutablePreferencesOf(stringPreferencesKey("theme") to "dark"))

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences) = error("rien ne s'écrit")
    }

    /** Écrits ne suffit pas : l'écran s'ouvrirait clair, puis passerait au sombre. */
    @Test
    fun `l'attente dure jusqu'à ce que l'écran puisse les lire`() = runTest(UnconfinedTestDispatcher()) {
        val reader = StandardTestDispatcher()
        val store = SettingsStore(data, TestScope(reader).backgroundScope)

        val waiting = launch { store.awaitWritten() }

        assertThat(waiting.isCompleted).isFalse()
        reader.scheduler.runCurrent()
        assertThat(waiting.isCompleted).isTrue()
        assertThat(store.settings.value).isEqualTo(AppSettings(theme = ThemeChoice.Dark))
    }
}
