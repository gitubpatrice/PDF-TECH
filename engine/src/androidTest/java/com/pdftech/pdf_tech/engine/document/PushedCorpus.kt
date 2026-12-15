package com.pdftech.pdf_tech.engine.document

import java.io.File

/**
 * Le corpus que `adb` pousse dans le stockage externe du test, hors du dépôt et de l'APK : le corpus réel (D-061, E2),
 * nommé `reel/…`, et le corpus de mesure (E3.2), nommé `mesures/…`.
 *
 * Sans instrumentation : le fournisseur du corpus ([com.pdftech.pdf_tech.engine.measure.CorpusProvider], E3.4) tourne
 * dans un processus qui n'en a pas, et [Corpus] la lit dès sa création. Les noms de ses dossiers ne s'écrivent qu'ici.
 */
internal object PushedCorpus {
    /** Le préfixe d'un fichier du corpus réel, dans l'oracle et dans ses faits. */
    const val REAL = "reel/"

    /** Le préfixe d'un fichier du corpus de mesure, dans ses cas. */
    const val MEASURES = "mesures/"

    /** Le dossier du corpus réel, sous [external], le stockage externe du test. */
    fun realFolderIn(external: File) = File(external, "corpus-reel")

    /** Le dossier du corpus de mesure, à côté du corpus réel. */
    fun measureFolderIn(external: File) = File(external, "corpus-mesures")

    /** [name] dans le corpus poussé sous [external] ; nul si ce n'est pas un nom de ce corpus. */
    fun fileIn(external: File, name: String): File? = when {
        name.startsWith(REAL) -> File(realFolderIn(external), name.removePrefix(REAL))
        name.startsWith(MEASURES) -> File(measureFolderIn(external), name.removePrefix(MEASURES))
        else -> null
    }
}
