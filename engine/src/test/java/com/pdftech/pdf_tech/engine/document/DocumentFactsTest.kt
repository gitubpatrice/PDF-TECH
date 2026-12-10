package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Les faits qu'aucun fichier du corpus ne distingue : sur un fichier sain, `/Count` dit juste. Le reste des faits est
 * prouvé sur le corpus, sous Android (`DocumentOpenerTest`).
 */
class DocumentFactsTest {

    @TempDir
    lateinit var folder: File

    /** Deux pages, dont une que deux parents désignent, sous un `/Count` qui en dit cinq : PdfRenderer en affiche trois. */
    @Test
    fun `the pages are the slots of the walk, never the count the tree claims`() {
        val file = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
            .put(2, "<< /Type /Pages /Kids [3 0 R 4 0 R 3 0 R] /Count 5 >>")
            .put(3, PAGE)
            .put(4, PAGE)
            .write(File(folder, "compte-faux.pdf"))

        TestOpenings.opened(file, folder).use { opened ->
            assertThat(opened.facts.pages).isEqualTo(SLOTS)
        }
    }

    private companion object {
        const val PAGE = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>"
        const val SLOTS = 3
    }
}
