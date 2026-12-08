package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.DocumentRight
import com.pdftech.pdf_tech.engine.contract.DocumentRight.ACCESSIBILITY
import com.pdftech.pdf_tech.engine.contract.DocumentRight.EXTRACT
import com.pdftech.pdf_tech.engine.contract.DocumentRight.MODIFY_ANNOTATION
import com.pdftech.pdf_tech.engine.contract.DocumentRight.MODIFY_ASSEMBLY
import com.pdftech.pdf_tech.engine.contract.DocumentRight.MODIFY_FORM
import com.pdftech.pdf_tech.engine.contract.DocumentRight.MODIFY_OTHER
import com.pdftech.pdf_tech.engine.contract.DocumentRight.PRINT
import com.pdftech.pdf_tech.engine.contract.DocumentRight.PRINT_HIGHRES
import org.junit.jupiter.api.Test

/** Les `/P` sont ceux du corpus (relus par pikepdf à sa production) : `chiffre-rc4-40`, `chiffre-aes-128`… */
class RightsTest {

    @Test
    fun `revision 2 derives the four later rights from bits 3 to 6`() {
        // -12 : bits 1, 2 et 4 à zéro. En R2, l'assemblage suit le bit 4 ; remplir, le bit 6 ; et ainsi de suite.
        assertThat(Rights.of(-12, 2).granted)
            .containsExactly(PRINT, EXTRACT, MODIFY_ANNOTATION, MODIFY_FORM, ACCESSIBILITY, PRINT_HIGHRES)
    }

    @Test
    fun `the same P grants other rights in revision 6, so it is never copied`() {
        val revision2 = Rights.of(-12, 2)
        val revision6 = Rights.of(-12, 6)

        assertThat(revision2.allows(MODIFY_ASSEMBLY)).isFalse()
        assertThat(revision6.allows(MODIFY_ASSEMBLY)).isTrue() // le bit 11 est levé dans -12
    }

    @Test
    fun `revision 3 and later read bits 9 to 12`() {
        val expected = Rights.ALL.granted - MODIFY_ASSEMBLY // -1028 : seul le bit 11 est baissé

        for (revision in 3..6) assertThat(Rights.of(-1028, revision).granted).isEqualTo(expected)
    }

    @Test
    fun `reads the owner-only file of the corpus`() {
        assertThat(Rights.ALL.granted - Rights.of(-3100, 6).granted)
            .containsExactly(MODIFY_OTHER, EXTRACT, MODIFY_ASSEMBLY, PRINT_HIGHRES)
    }

    @Test
    fun `faithful printing needs printing, as qpdf reads it`() {
        // -8 : `limites/chiffre-impression-fidele-seule`, bits 1 à 3 baissés, le bit 12 levé ; qpdf n'y lit pas
        // l'impression fidèle.
        for (revision in 3..6) {
            assertThat(Rights.of(-8, revision).granted).isEqualTo(Rights.ALL.granted - PRINT - PRINT_HIGHRES)
        }
    }

    @Test
    fun `rewriting each right one by one keeps every combination that can be read`() {
        val all = DocumentRight.entries
        for (mask in 0 until (1 shl all.size)) {
            val rights = Rights(all.filterIndexed { index, _ -> mask and (1 shl index) != 0 }.toSet())
            val readable = if (PRINT in rights.granted) rights else Rights(rights.granted - PRINT_HIGHRES)

            assertThat(Rights.of(rights.toAccessPermission().permissionBytes, 6)).isEqualTo(readable)
        }
    }
}
