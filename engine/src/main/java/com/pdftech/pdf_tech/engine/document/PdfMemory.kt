package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import java.io.File

/**
 * La mémoire de travail de PdfBox pour un document (R-14) : [MAIN_MEMORY_BYTES] en mémoire, le reste dans des
 * fichiers. Sans ce réglage, PdfBox garde tout en mémoire (bytecode de PdfBox-Android 2.0.27.0). Repris du prototype
 * (`pdf/PdfMemory.kt`).
 */
internal object PdfMemory {
    const val MAIN_MEMORY_BYTES = 32L * 1024 * 1024

    /** Les fichiers de travail vont dans [scratchDir], dans l'espace de la tâche ou de la session (R-17). */
    fun setting(scratchDir: File): MemoryUsageSetting =
        MemoryUsageSetting.setupMixed(MAIN_MEMORY_BYTES).setTempDir(scratchDir)
}
