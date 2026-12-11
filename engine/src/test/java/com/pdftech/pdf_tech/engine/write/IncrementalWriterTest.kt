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
 * Les trois défauts de PdfBox que corrige [IncrementalWriter] : le `/Size` d'un trailer classique compte les objets de
 * tout le fichier ; une table en flux a une entrée pour elle-même ; une révision garde le premier élément de `/ID`, qui
 * fait la clé d'un document chiffré, quelle que soit la forme de `/ID`.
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

    /**
     * Un premier élément de `/ID` désigné par une référence : PdfBox le prendrait tel quel pour une chaîne, et
     * échouerait. Quand l'analyse a lu ce qu'il désigne (le catalogue le désigne aussi), la révision le garde.
     */
    @Test
    fun `a first identifier designated by a reference that PdfBox read is kept`() {
        val objects = mapOf(9 to "($PERMANENT)")
        val input = IrregularFiles.onePage(File(folder, "id-lu.pdf"), ID_BY_REFERENCE, objects, catalog = "/Lu 9 0 R")

        assertThat(firstId(rotated(input)).string).isEqualTo(PERMANENT)
    }

    /**
     * L'analyse ne lit pas ce que désigne un tableau du trailer : ce premier élément reste sans cible, il compte comme
     * absent, et le document en clair reçoit un `/ID` neuf, plutôt qu'une révision qui échoue.
     */
    @Test
    fun `a first identifier designated by a reference that PdfBox did not read is replaced`() {
        val input = IrregularFiles.onePage(File(folder, "id-non-lu.pdf"), ID_BY_REFERENCE, mapOf(9 to "($PERMANENT)"))

        assertThat(firstId(rotated(input)).bytes).hasLength(MD5_BYTES)
    }

    /** Un document en clair sans `/ID` en reçoit un neuf, une empreinte de seize octets, comme PdfBox le fait. */
    @Test
    fun `a plain file without an identifier receives a new one`() {
        val input = IrregularFiles.onePage(File(folder, "sans-id.pdf"), trailer = "")

        assertThat(firstId(rotated(input)).bytes).hasLength(MD5_BYTES)
    }

    /**
     * Le premier élément de `/ID` entre dans la clé d'un document chiffré. D'un `/ID` d'un seul élément, PdfBox ferait
     * un `/ID` neuf, qui rendrait le document illisible ; la révision garde ce premier élément.
     */
    @Test
    fun `an encrypted file whose identifier holds a single string stays readable`() {
        val input = IrregularFiles.encrypted(File(folder, "un-seul-id.pdf"), id = null) { trailer ->
            trailer.replace(Regex("""/ID\s*\[\s*(<[0-9A-Fa-f]+>)\s*<[0-9A-Fa-f]+>\s*]"""), "/ID [$1]")
        }

        assertThat(noteOf(rotated(input, IrregularFiles.USER))).isEqualTo(IrregularFiles.NOTE_TEXT)
    }

    /**
     * Un document chiffré sans `/ID` a sa clé faite d'octets vides : la révision lui donne un `/ID` dont le premier
     * élément est vide, plutôt que l'`/ID` neuf de PdfBox.
     */
    @Test
    fun `an encrypted file without an identifier stays readable`() {
        val empty = COSArray().apply { repeat(2) { add(COSString(ByteArray(0))) } }
        val input = IrregularFiles.encrypted(File(folder, "chiffre-sans-id.pdf"), empty) { trailer ->
            trailer.replace(Regex("""/ID\s*\[[^\]]*]"""), "")
        }

        assertThat(noteOf(rotated(input, IrregularFiles.USER))).isEqualTo(IrregularFiles.NOTE_TEXT)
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

    /** La première page tournée d'un quart de tour, ajoutée en révision ; [input] ouvert avec [password]. */
    private fun rotated(input: File, password: String = ""): ByteArray = PDDocument.load(input, password).use { document ->
        val page = document.getPage(0)
        page.rotation = QUARTER_TURN
        added(document, input, setOf(page.cosObject))
    }

    /** Le premier élément de `/ID` dans le dernier trailer de [pdf]. */
    private fun firstId(pdf: ByteArray): COSString =
        PDDocument.load(pdf).use { it.document.documentID.getObject(0) as COSString }

    /** La note de la première page de [pdf], rouvert avec le mot de passe de l'utilisateur. */
    private fun noteOf(pdf: ByteArray): String? = PDDocument.load(pdf, IrregularFiles.USER).use { document ->
        document.getPage(0).cosObject.getString(IrregularFiles.NOTE)
    }

    private fun added(document: PDDocument, input: File, objects: Set<COSDictionary>): ByteArray =
        RandomAccessBufferedFileInputStream(input).use { source ->
            ByteArrayOutputStream().also { IncrementalWriter.write(document, source, objects, it) {} }.toByteArray()
        }

    private companion object {
        const val PAGES = 4
        const val QUARTER_TURN = 90
        const val PERMANENT = "permanent"
        const val ID_BY_REFERENCE = "/ID [9 0 R <00>]"
        const val MD5_BYTES = 16
        const val SIGNATURE_BYTES = 64
        const val BYTE_RANGE_ITEMS = 4
        const val WIDE_NUMBER = 1_000_000_000L
    }
}
