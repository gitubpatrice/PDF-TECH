package com.pdftech.pdf_tech.engine.overlay

import com.google.common.truth.Truth.assertThat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import org.junit.jupiter.api.Test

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

    @Test
    fun `a content that does not decode names nothing`() {
        val broken = stream("/F1 Tf ").apply { setItem(COSName.FILTER, COSName.getPDFName("Inconnu")) }

        assertThat(ContentNames.of(broken, known) {}).isEmpty()
    }

    private fun names(content: String) = ContentNames.of(stream("$content "), known) {}

    private fun stream(content: String) =
        COSStream().apply { createOutputStream().use { it.write(content.toByteArray(Charsets.ISO_8859_1)) } }
}
