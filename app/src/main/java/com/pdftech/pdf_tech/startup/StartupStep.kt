package com.pdftech.pdf_tech.startup

import android.util.Log
import com.pdftech.pdf_tech.core.loadOrFailure

/** Ce que rend l'étape [name] du démarrage, nul si elle échoue : ni les suivantes ni l'appli n'en dépendent. */
internal suspend fun <T : Any> startupStep(name: String, block: suspend () -> T): T? = loadOrFailure(block)
    // La classe seulement : un message porterait un nom de fichier (R-25).
    .onFailure { Log.w("Startup", "$name : ${it.javaClass.name}") }
    .getOrNull()
