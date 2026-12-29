package com.pdftech.pdf_tech.core

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class TextSearchTest {
    @Test
    fun `neither case nor accents matter, on either side`() {
        assertThat("Relevé d'été.pdf".holds("releve d'ete")).isTrue()
        assertThat("RELEVE.PDF".holds("Relevé")).isTrue()
        // Un nom venu d'un Mac porte ses accents à part.
        assertThat("Releve\u0301.pdf".holds("relevé")).isTrue()
    }

    @Test
    fun `the spaces around what is searched do not count, the others do`() {
        assertThat("Contrat de bail.pdf".holds(" bail ")).isTrue()
        assertThat("Contrat de bail.pdf".holds("de  bail")).isFalse()
    }

    @Test
    fun `what is not there is not found`() = assertThat("Contrat.pdf".holds("facture")).isFalse()
}
