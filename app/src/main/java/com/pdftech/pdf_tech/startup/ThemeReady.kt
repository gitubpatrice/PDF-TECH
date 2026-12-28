package com.pdftech.pdf_tech.startup

import com.pdftech.pdf_tech.data.settings.SettingsStore
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Le moment d'ouvrir l'écran : son thème est connu, ou l'on a assez attendu (D-065, E3). */
class ThemeReady internal constructor(
    private val legacy: LegacyStartup,
    private val settings: SettingsStore,
    private val patience: Duration,
) {
    @Inject
    constructor(legacy: LegacyStartup, settings: SettingsStore) : this(legacy, settings, PATIENCE)

    /**
     * Attend la reprise de la 1.x et la lecture des réglages, pour ne pas s'ouvrir dans un thème puis dans un autre ;
     * [patience] au plus : passé ce délai, le thème suivra.
     */
    suspend fun await() {
        withTimeoutOrNull(patience) {
            legacy.awaitTakeover()
            startupStep("lecture des réglages") { settings.awaitWritten() }
        }
    }

    private companion object {
        val PATIENCE = 2.seconds
    }
}
