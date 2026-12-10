package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import java.io.File

/**
 * La mémoire de travail de PdfBox pour un document (R-14) : au plus [mainMemoryBytes] en mémoire, le reste dans des
 * fichiers de [scratchDir], dans l'espace de la tâche ou de la session (R-17). Sans ce réglage, PdfBox garde tout en
 * mémoire (bytecode de PdfBox-Android 2.0.27.0) ; construit ici, il porte toujours son dossier. Zéro octet en mémoire,
 * c'est tout en fichiers (`MemoryUsageSetting`, même bytecode) : ce que font les tests qui en vérifient le ménage.
 * Repris du prototype (`pdf/PdfMemory.kt`).
 */
internal class PdfMemory(
    /** Le dossier où PdfBox déborde. */
    val scratchDir: File,
    mainMemoryBytes: Long = MAIN_MEMORY_BYTES,
) {
    val setting: MemoryUsageSetting = MemoryUsageSetting.setupMixed(mainMemoryBytes).setTempDir(scratchDir)

    companion object {
        const val MAIN_MEMORY_BYTES = 32L * 1024 * 1024
    }
}
