package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.Password
import java.io.File
import java.io.RandomAccessFile

/** Les ouvertures des tests, JVM et instrumentés : la vraie ouverture du moteur ([DocumentOpener]), sur un fichier. */
internal object TestOpenings {
    /** Un débordement sans plafond qui compte : ces tests ne mesurent pas le disque. */
    const val UNBOUNDED = Long.MAX_VALUE

    /** [input] ouvert avec [password], sa mémoire de travail dans `scratch/` de [folder] ; il doit s'ouvrir. */
    fun opened(input: File, folder: File, password: String? = null): OpenedDocument {
        val opening = opening(input, PdfMemory(scratchIn(folder), UNBOUNDED, TestLimits.NO_WORKING_CEILING), password)
        return (opening as Opening.Opened).document
    }

    /** Ce que donne l'ouverture de [input] avec [memory] et [password], sous [checkpoint]. */
    fun opening(input: File, memory: PdfMemory, password: String? = null, checkpoint: () -> Unit = {}): Opening =
        DocumentOpener.open(RandomAccessFile(input, "r").channel, password?.let(::Password), memory, checkpoint)

    /** `scratch/` de [folder], créé au besoin. */
    fun scratchIn(folder: File): File = File(folder, "scratch").apply { mkdirs() }
}
