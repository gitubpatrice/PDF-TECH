package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import java.io.File

/**
 * La mémoire de travail de PdfBox pour un document (R-14) : au plus [mainMemoryBytes] en mémoire, puis au plus
 * [overflowBytes] dans un fichier de [scratchDir], dans l'espace de la tâche ou de la session (R-17). Sans ce réglage,
 * PdfBox garde tout en mémoire (bytecode de PdfBox-Android 2.0.27.0) ; construit ici, il porte toujours son dossier et
 * son plafond. Le plafond borne ce qu'un fichier peut faire écrire sur le téléphone (D-059) : PdfBox décode chaque flux
 * d'objets à l'ouverture, et un flux de quelques Ko peut décoder en gigaoctets ; atteint, il est un manque de place
 * ([WatchedScratch]). Zéro octet en mémoire, c'est tout en fichier (`MemoryUsageSetting`, même bytecode) : ce que font
 * les tests qui en vérifient le ménage. Repris du prototype (`pdf/PdfMemory.kt`).
 */
internal class PdfMemory(
    /** Le dossier où PdfBox déborde. */
    val scratchDir: File,
    /** Ce que PdfBox peut écrire dans [scratchDir], au plus. */
    overflowBytes: Long,
    mainMemoryBytes: Long = MAIN_MEMORY_BYTES,
) {
    val setting: MemoryUsageSetting = MemoryUsageSetting
        .setupMixed(mainMemoryBytes, storageBytes(mainMemoryBytes, overflowBytes))
        .setTempDir(scratchDir)

    companion object {
        const val MAIN_MEMORY_BYTES = 32L * 1024 * 1024

        /**
         * Le plafond de PdfBox, qui compte la mémoire et le fichier ensemble ; au moins un octet, car zéro ou moins
         * voudrait dire « sans plafond » (`MemoryUsageSetting`, même bytecode).
         */
        private fun storageBytes(mainMemoryBytes: Long, overflowBytes: Long): Long =
            (mainMemoryBytes + overflowBytes.coerceAtMost(Long.MAX_VALUE - mainMemoryBytes)).coerceAtLeast(1)
    }
}
