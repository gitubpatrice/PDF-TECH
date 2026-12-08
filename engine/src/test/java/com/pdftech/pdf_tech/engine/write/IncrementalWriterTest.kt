package com.pdftech.pdf_tech.engine.write

import com.google.common.truth.Truth.assertThat
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.RandomAccessBufferedFileInputStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Les deux défauts de PdfBox que corrige [IncrementalWriter] : le `/Size` d'un trailer classique compte les objets de
 * tout le fichier ; une table en flux a une entrée pour elle-même.
 */
class IncrementalWriterTest {

    @TempDir
    lateinit var folder: File

    @Test
    fun `an addition that rewrites a low object keeps the size of the whole file`() {
        val input = original(streamTable = false)

        val output = rotated(input)

        assertThat(XrefFiles.lastSection(output)).startsWith("xref")
        assertThat(XrefFiles.lastSize(output)).isEqualTo(XrefFiles.highestObject(output) + 1)
        assertThat(XrefFiles.lastSize(output)).isEqualTo(XrefFiles.lastSize(input.readBytes()))
    }

    @Test
    fun `an addition with new objects counts them`() {
        val input = original(streamTable = false)

        val output = PDDocument.load(input).use { document ->
            val page = document.getPage(0)
            page.cosObject.setItem(COSName.getPDFName("Essai"), COSDictionary()) // un dictionnaire neuf, numéroté
            added(document, input, setOf(page.cosObject))
        }

        assertThat(XrefFiles.lastSize(output)).isEqualTo(XrefFiles.highestObject(output) + 1)
        assertThat(XrefFiles.lastSize(output)).isGreaterThan(XrefFiles.lastSize(input.readBytes()))
    }

    @Test
    fun `an addition to a stream table lists every object it writes, the stream included`() {
        val input = original(streamTable = true)

        val output = rotated(input)

        val start = XrefFiles.startxref(output)
        val written = Regex("""(?m)^(\d+) 0 obj""").findAll(output.toString(Charsets.ISO_8859_1))
            .filter { it.range.first >= input.length() }
            .associate { it.groupValues[1].toInt() to it.range.first.toLong() }
        assertThat(XrefFiles.lastSection(output)).contains("/XRef")
        assertThat(written).containsEntry(XrefFiles.objectAt(output, start), start.toLong())
        assertThat(XrefFiles.streamEntries(output)).isEqualTo(written)
        assertThat(XrefFiles.lastSize(output)).isEqualTo(XrefFiles.highestObject(output) + 1)
    }

    private fun original(streamTable: Boolean): File =
        XrefFiles.pages(File(folder, "entree.pdf"), PAGES, streamTable)

    /** La première page tournée d'un quart de tour, ajoutée en révision. */
    private fun rotated(input: File): ByteArray = PDDocument.load(input).use { document ->
        val page = document.getPage(0)
        page.rotation = 90
        added(document, input, setOf(page.cosObject))
    }

    private fun added(document: PDDocument, input: File, objects: Set<COSDictionary>): ByteArray =
        RandomAccessBufferedFileInputStream(input).use { source ->
            ByteArrayOutputStream().also { IncrementalWriter.write(document, source, objects, it) }.toByteArray()
        }

    private companion object {
        const val PAGES = 4
    }
}
