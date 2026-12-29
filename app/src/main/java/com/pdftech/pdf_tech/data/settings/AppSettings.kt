package com.pdftech.pdf_tech.data.settings

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

/** Le thème choisi. [code] est écrit dans les données de l'utilisateur : il ne change plus. */
enum class ThemeChoice(val code: String) {
    System("system"),
    Light("light"),
    Dark("dark"),
}

/** Les réglages, chacun avec ce qu'il vaut tant que rien n'est choisi. */
data class AppSettings(
    val theme: ThemeChoice = ThemeChoice.System,

    /** La visionneuse en couleurs inversées. */
    val nightReading: Boolean = false,

    /** Parcourir tout le stockage du téléphone, au lieu du sélecteur d'Android. */
    val fullStorage: Boolean = false,
)

/** Où sont les réglages dans les données de l'appli. En clair : ils ne disent rien de personne (D-065, A5). */
internal object SettingsEntries {
    private val THEME = stringPreferencesKey("theme")
    private val NIGHT_READING = booleanPreferencesKey("night_reading")
    private val FULL_STORAGE = booleanPreferencesKey("full_storage")

    fun of(preferences: Preferences): AppSettings {
        val initial = AppSettings()
        return AppSettings(
            theme = ThemeChoice.entries.firstOrNull { it.code == preferences[THEME] } ?: initial.theme,
            nightReading = preferences[NIGHT_READING] ?: initial.nightReading,
            fullStorage = preferences[FULL_STORAGE] ?: initial.fullStorage,
        )
    }

    fun put(preferences: MutablePreferences, theme: ThemeChoice) {
        preferences[THEME] = theme.code
    }

    fun put(preferences: MutablePreferences, fullStorage: Boolean) {
        preferences[FULL_STORAGE] = fullStorage
    }

    /** Ce que [older] dit et que personne n'a encore choisi ici : un choix déjà fait gagne (D-065, B4). */
    fun complete(preferences: MutablePreferences, older: AppSettings) {
        fun <T> put(key: Preferences.Key<T>, value: T) {
            if (key !in preferences) preferences[key] = value
        }
        put(THEME, older.theme.code)
        put(NIGHT_READING, older.nightReading)
        put(FULL_STORAGE, older.fullStorage)
    }
}
