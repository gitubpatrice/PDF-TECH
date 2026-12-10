package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import java.io.File

/**
 * La mémoire de travail de PdfBox pour un document (R-14) : d'abord en mémoire, puis dans un fichier de [scratchDir],
 * dans l'espace de la tâche ou de la session (R-17). Sans ce réglage, PdfBox garde tout en mémoire (bytecode de
 * PdfBox-Android 2.0.27.0) ; construit ici, il porte toujours son dossier et son plafond, le plus petit de deux :
 * - [ceiling], relatif à la taille du document ([WorkingLimit], D-060, décision 4) : PdfBox décode chaque flux d'objets
 *   à l'ouverture, et un flux de quelques Ko peut se décoder en gigaoctets ;
 * - la place : la mémoire principale, et les [overflowBytes] octets que le disque peut accorder (D-059).
 *
 * Atteint, c'est un manque de mémoire de travail ([WatchedScratch]), que nomme le plafond qui borne ([ceilingBinds]).
 * Zéro octet en mémoire, c'est tout en fichier (`MemoryUsageSetting`, même bytecode) : ce que font les tests qui en
 * vérifient le ménage. Repris du prototype (`pdf/PdfMemory.kt`).
 */
internal class PdfMemory(
    /** Le dossier où PdfBox déborde. */
    val scratchDir: File,
    /** Ce que PdfBox peut écrire dans [scratchDir], au plus : la place que le disque peut accorder. */
    overflowBytes: Long,
    /** Le plafond relatif du document. */
    val ceiling: Limit,
    mainMemoryBytes: Long = MAIN_MEMORY_BYTES,
) {
    /**
     * Le plafond relatif borne avant la place : l'atteindre, c'est le document qui demande trop, pas le disque qui
     * manque. À égalité, il borne : le document demande au moins cela, quelle que soit la place.
     */
    val ceilingBinds: Boolean

    val setting: MemoryUsageSetting

    init {
        // La mémoire principale est prise dans le plafond : `MemoryUsageSetting` relèverait à elle un plafond plus petit
        // (`<init>`, même bytecode).
        val main = minOf(mainMemoryBytes, ceiling.ceiling)
        val room = main plusSaturated overflowBytes.coerceAtLeast(0)
        ceilingBinds = ceiling.ceiling <= room
        // Au moins un octet : zéro ou moins voudrait dire « sans plafond » (même bytecode).
        val storage = minOf(ceiling.ceiling, room).coerceAtLeast(1)
        setting = MemoryUsageSetting.setupMixed(main, storage).setTempDir(scratchDir)
    }

    companion object {
        const val MAIN_MEMORY_BYTES = 32L * 1024 * 1024
    }
}
