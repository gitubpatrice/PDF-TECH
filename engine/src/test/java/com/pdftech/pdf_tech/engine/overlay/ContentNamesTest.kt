package com.pdftech.pdf_tech.engine.overlay

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.document.disguisedOutOfMemory
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Les noms que cite le contenu d'une apparence (D-062, D.4, point 6). */
class ContentNamesTest {
    private val known = setOf("F1", "Im", "GS")

    @Test
    fun `a name ends at a blank or at a delimiter`() {
        assertThat(names("/F1 12 Tf /GS\ngs [/Im]")).containsExactly("F1", "GS", "Im")
        assertThat(names("/F1/Im<</GS(x)>>")).containsExactly("F1", "Im", "GS")
    }

    @Test
    fun `only the names asked for are kept, whole`() {
        assertThat(names("/F12 12 Tf F1 /Autre gs / F1")).isEmpty()
    }

    /** Un nom à cheval sur deux tampons se lit entier ; le point d'annulation se lit à chaque tampon. */
    @Test
    fun `a long content is read buffer by buffer`() {
        var read = 0
        val content = " ".repeat(DEFAULT_BUFFER_SIZE - 2) + "/F1 " + " ".repeat(2 * DEFAULT_BUFFER_SIZE)

        assertThat(ContentNames.of(stream(content), known) { read++ }).containsExactly("F1")
        assertThat(read).isAtLeast(4)
    }

    /** Un nom se compare tel que PdfBox le lit : décodé de ses `#xx`, puis d'UTF-8, sinon de Windows-1252. */
    @Test
    fun `a name is read as PdfBox reads it`() {
        val accented = setOf("Fé", "A B", "F#G", "F#")
        val utf8 = String("/Fé ".toByteArray(), Charsets.ISO_8859_1)

        listOf(utf8, "/F\u00e9 ", "/F#C3#A9 ", "/F#e9 ").forEach { written ->
            assertWithMessage(written).that(ContentNames.of(stream(written), accented) {}).containsExactly("Fé")
        }
        assertThat(ContentNames.of(stream("/A#20B /F#G /F# "), accented) {}).containsExactly("A B", "F#G", "F#")
    }

    /** PdfBox refuse un filtre donné deux fois ; l'annotation reste, sans rien emprunter à la page. */
    @Test
    fun `a content that does not decode names nothing`() {
        val twice = COSArray().apply { repeat(2) { add(COSName.getPDFName("ASCIIHexDecode")) } }
        val broken = stream("/F1 Tf ").apply { setItem(COSName.FILTER, twice) }

        assertThat(ContentNames.of(broken, known) {}).isEmpty()
    }

    /**
     * Deux lignes de 256 Mio : PdfBox les allouerait avant de lire le premier octet. Sous ce filtre, il ne les emploie pas : sans
     * le jugement, le nom se lirait.
     */
    @Test
    fun `a predictor of huge rows names nothing`() {
        val rows = COSDictionary().apply {
            setInt("Predictor", 12)
            setInt("Columns", 1 shl 28)
        }
        val content = stream("2F4631205466203E").apply { setItem(COSName.FILTER, COSName.getPDFName("ASCIIHexDecode")) }
        assertThat(ContentNames.of(content, known) {}).containsExactly("F1")

        content.setItem(COSName.DECODE_PARMS, rows)

        assertThat(ContentNames.of(content, known) {}).isEmpty()
    }

    @Test
    fun `a cancellation or an exhausted heap goes through`() {
        assertThrows<JobCancelledException> { ContentNames.of(stream("/F1 "), known) { throw JobCancelledException() } }
        assertThrows<NullPointerException> { ContentNames.of(stream("/F1 "), known) { throw disguisedOutOfMemory() } }
    }

    private fun names(content: String) = ContentNames.of(stream("$content "), known) {}

    private fun stream(content: String) =
        COSStream().apply { createOutputStream().use { it.write(content.toByteArray(Charsets.ISO_8859_1)) } }
}
