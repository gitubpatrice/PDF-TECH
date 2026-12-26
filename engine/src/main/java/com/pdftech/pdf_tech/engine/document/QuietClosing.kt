package com.pdftech.pdf_tech.engine.document

import android.os.ParcelFileDescriptor
import java.io.IOException

/** Ferme ce descripteur, sans lever : une fin de tâche ou de session ne lève pas. */
internal fun ParcelFileDescriptor.closeQuietly() {
    try {
        close()
    } catch (expected: IOException) {
        // Déjà fermé, ou fermeture refusée : il n'y a rien d'autre à en faire.
    }
}
