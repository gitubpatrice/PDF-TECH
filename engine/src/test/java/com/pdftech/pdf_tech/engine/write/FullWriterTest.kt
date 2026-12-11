package com.pdftech.pdf_tech.engine.write

import com.google.common.truth.Truth.assertThat
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * [FullWriter] écrit toujours une table classique : la table en flux de PdfBox-Android 2.0.27 n'a pas d'entrée pour
 * elle-même, et un trailer classique tiré d'une table en flux n'en garde pas les entrées propres.
 */
class FullWriterTest {

    @TempDir
    lateinit var folder: File

    @Test
    fun `a document read from a stream table is rewritten with a classic table`() {
        val input = XrefFiles.pages(File(folder, "entree.pdf"), PAGES, streamTable = true)

        val output = rewritten(input)

        val trailer = XrefFiles.lastSection(output)
        assertThat(trailer).startsWith("xref")
        STREAM_ONLY_ENTRIES.forEach { assertThat(trailer).doesNotContain(it) }
        assertThat(XrefFiles.lastSize(output)).isEqualTo(XrefFiles.highestObject(output) + 1)
    }

    @Test
    fun `a document read from a classic table keeps a classic table`() {
        val input = XrefFiles.pages(File(folder, "entree.pdf"), PAGES, streamTable = false)

        assertThat(XrefFiles.lastSection(rewritten(input))).startsWith("xref")
    }

    /**
     * Il compte chaque objet qu'il écrit, par l'en-tête que `COSWriter` passe à la sortie (D-060, décision 8) : autant
     * que la borne en a compté, et que la table en décrit. Sans ce compte, la progression de l'écriture resterait au
     * début de sa phase.
     */
    @Test
    fun `it counts each object it writes, as the bound counted them and as the table describes them`() {
        val input = XrefFiles.pages(File(folder, "entree.pdf"), PAGES, streamTable = true)
        val written = mutableListOf<Long>()

        val (counted, output) = PDDocument.load(input).use { document ->
            val counted = WrittenSize.ofFullSave(document.document, encrypts = false) {}.objects
            counted to ByteArrayOutputStream().also { FullWriter.write(document, it, written::add) }.toByteArray()
        }

        assertThat(written).isEqualTo((1L..written.size).toList())
        assertThat(written.last()).isEqualTo(counted)
        assertThat(written.last()).isEqualTo(XrefFiles.highestObject(output).toLong())
    }

    private fun rewritten(input: File): ByteArray = PDDocument.load(input).use { document ->
        ByteArrayOutputStream().also { FullWriter.write(document, it) {} }.toByteArray()
    }

    private companion object {
        const val PAGES = 3

        /** Les entrées d'un dictionnaire de table en flux (ISO 32000-1, tableaux 5 et 17), hors d'un trailer classique. */
        val STREAM_ONLY_ENTRIES = listOf("/XRef", "/W ", "/W[", "/Index", "/Filter", "/DecodeParms")
    }
}
