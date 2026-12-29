package com.pdftech.pdf_tech.data.settings

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class SettingsEntriesTest {
    private val older = AppSettings(ThemeChoice.Dark, nightReading = true, fullStorage = true)

    @Test
    fun `nothing chosen gives the initial settings`() {
        assertThat(SettingsEntries.of(emptyPreferences())).isEqualTo(AppSettings())
    }

    @Test
    fun `what the older version chose is taken whole`() {
        val preferences = mutablePreferencesOf()

        SettingsEntries.complete(preferences, older)

        assertThat(SettingsEntries.of(preferences)).isEqualTo(older)
    }

    /** Une reprise rejouée ne défait pas ce que l'utilisateur a choisi depuis. */
    @Test
    fun `a choice already made here wins`() {
        val chosen = AppSettings(ThemeChoice.Light, nightReading = false, fullStorage = false)
        val preferences = mutablePreferencesOf()
        SettingsEntries.complete(preferences, chosen)

        SettingsEntries.complete(preferences, older)

        assertThat(SettingsEntries.of(preferences)).isEqualTo(chosen)
    }

    @Test
    fun `a chosen theme changes nothing else`() {
        val preferences = mutablePreferencesOf()
        SettingsEntries.complete(preferences, older)

        SettingsEntries.put(preferences, ThemeChoice.Light)

        assertThat(SettingsEntries.of(preferences)).isEqualTo(older.copy(theme = ThemeChoice.Light))
    }

    /** Ces mots sont dans les données des utilisateurs : en renommer un leur ferait perdre leur thème. */
    @Test
    fun `the written words do not change`() {
        val read = listOf("system", "light", "dark").map { word ->
            SettingsEntries.of(mutablePreferencesOf(stringPreferencesKey("theme") to word)).theme
        }

        assertThat(read).containsExactly(ThemeChoice.System, ThemeChoice.Light, ThemeChoice.Dark).inOrder()
        assertThat(SettingsEntries.of(mutablePreferencesOf(stringPreferencesKey("theme") to "sepia")).theme)
            .isEqualTo(ThemeChoice.System)
    }
}
