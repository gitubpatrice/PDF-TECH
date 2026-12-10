package com.pdftech.pdf_tech.engine.write

import com.google.common.truth.Truth.assertThat
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.io.RandomAccessBufferedFileInputStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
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

    /**
     * Une page dont l'annotation, écrite en ligne, porte en ligne un dictionnaire de signature : la révision le récrit,
     * et `COSWriter` prend sa branche de signature, qui sans signataire n'écrit rien (D-060, décision 2). La sortie
     * serait vide ; l'écriture lève.
     */
    @Test
    fun `an addition that would rewrite a signature dictionary in line is refused rather than left empty`() {
        val input = original(streamTable = false)

        PDDocument.load(input).use { document ->
            val page = document.getPage(0).cosObject
            page.setItem(COSName.ANNOTS, COSArray().apply { add(widgetWithSignatureInLine()) })
            page.setInt(COSName.ROTATE, QUARTER_TURN)

            assertThrows<IllegalStateException> { added(document, input, setOf(page)) }
        }
    }

    private fun widgetWithSignatureInLine(): COSDictionary {
        val signature = COSDictionary().apply {
            setItem(COSName.TYPE, COSName.SIG)
            setItem(COSName.CONTENTS, COSString(ByteArray(SIGNATURE_BYTES)))
            // Des nombres longs : la plage récrite par PdfBox tient dans leur place, et il n'y lève pas.
            setItem(COSName.BYTERANGE, COSArray().apply { repeat(BYTE_RANGE_ITEMS) { add(COSInteger.get(WIDE_NUMBER)) } })
        }
        return COSDictionary().apply {
            setItem(COSName.TYPE, COSName.ANNOT)
            setItem(COSName.SUBTYPE, COSName.WIDGET)
            setItem(COSName.V, signature)
        }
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
        const val QUARTER_TURN = 90
        const val SIGNATURE_BYTES = 64
        const val BYTE_RANGE_ITEMS = 4
        const val WIDE_NUMBER = 1_000_000_000L
    }
}
