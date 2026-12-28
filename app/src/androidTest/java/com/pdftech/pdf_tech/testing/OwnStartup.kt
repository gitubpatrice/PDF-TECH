package com.pdftech.pdf_tech.testing

import android.content.Context
import com.pdftech.pdf_tech.PdfTechApplication
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

private const val OWN_STARTUP_MILLIS = 30_000L

/**
 * Attend que l'appli qui porte les tests ait fini son propre démarrage : son ménage emporterait ce qu'un test vient de poser,
 * les fichiers de la 1.x comme les permissions qu'aucun de ses récents ne tient.
 */
fun awaitOwnStartup(context: Context) = runBlocking {
    val app = context.applicationContext as PdfTechApplication
    withTimeout(OWN_STARTUP_MILLIS) {
        app.startup.work?.join()
        app.legacyStartup.work?.join()
    }
}
