package com.pdftech.pdf_tech.engine.measure

import com.pdftech.pdf_tech.engine.job.DocumentTool
import com.pdftech.pdf_tech.engine.job.ModifyScope
import com.pdftech.pdf_tech.engine.write.Revision
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.io.ScratchFile
import com.tom_roush.pdfbox.pdmodel.PDDocument

/**
 * Ce que la mesure lit de la mémoire (D-061, E3, précisions de conception, points 4 et 5) : le tas du processus, et
 * les pages de la mémoire de travail de PdfBox du document en cours, que [MeasuringTool] lui donne.
 */
internal class MemoryProbe {
    @Volatile
    private var scratch: ScratchFile? = null

    fun heapBytes(): Long = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }

    /**
     * Les pages de 4 Kio de la mémoire de travail, mémoire principale et fichier d'appoint ensemble, l'unité de son
     * plafond : `pageCount` est leur plus-haut, qui ne revient à 0 qu'à la fermeture (bytecode de `getNewPage` et de
     * `close`, PdfBox-Android 2.0.27). 0 avant que le document soit connu.
     */
    fun scratchPages(): Int = scratch?.let { PAGE_COUNT.getInt(it) } ?: 0

    fun watch(document: PDDocument) {
        scratch = SCRATCH_FILE.get(document.document) as ScratchFile
    }

    /**
     * Oublie le document, à la fin d'une étape : `close` ne rend pas les pages de la mémoire principale
     * (`inMemoryStoragePages`, bytecode de PdfBox-Android 2.0.27), et une `ScratchFile` gardée ici les ferait porter à
     * l'étape suivante, jusqu'à toute la mémoire principale, que `:pdf` n'a pas.
     */
    fun forget() {
        scratch = null
    }

    private companion object {
        val SCRATCH_FILE = COSDocument::class.java.getDeclaredField("scratchFile").apply { isAccessible = true }
        val PAGE_COUNT = ScratchFile::class.java.getDeclaredField("pageCount").apply { isAccessible = true }
    }
}

/**
 * L'outil réel, que la mesure enveloppe sans rien y changer : à [revision], que `check` comme `run` appellent document
 * ouvert, il donne le document à [memory]. Le code de production ne reçoit aucun crochet.
 */
internal class MeasuringTool(private val tool: DocumentTool, private val memory: MemoryProbe) : DocumentTool {
    override fun modify(document: PDDocument, scope: ModifyScope) = tool.modify(document, scope)

    override fun revision(document: PDDocument, checkpoint: () -> Unit): Revision {
        memory.watch(document)
        return tool.revision(document, checkpoint)
    }
}
