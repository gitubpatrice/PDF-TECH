package com.pdftech.pdf_tech.engine.service

import android.content.Context
import android.os.Build
import org.json.JSONArray
import java.io.File

/**
 * Ce que les tests de la partie E exportent pour la relecture sur PC (D-061) : sous le stockage externe du test,
 * `partie-e/`, que `adb pull` rapatrie dans `out/` avant toute désinstallation de l'APK de test, qui l'effacerait.
 */
internal object ProofExport {
    /** `partie-e/` : les photographies des dossiers de l'appli le laissent hors champ. */
    fun root(context: Context): File = File(checkNotNull(context.getExternalFilesDir(null)), "partie-e")

    /** Le dossier d'une exécution de [suite] : l'appareil, son API, l'heure. */
    fun run(context: Context, suite: String): File {
        val device = "${Build.MODEL.replace(' ', '_')}-api${Build.VERSION.SDK_INT}"
        return File(root(context), "$suite/$device-${System.currentTimeMillis()}")
    }

    /** [fiches], écrites dans [file] : une liste JSON, lisible à l'œil. */
    fun write(file: File, fiches: List<Any>) {
        file.parentFile?.mkdirs()
        file.writeText(JSONArray(fiches).toString(1))
    }
}
