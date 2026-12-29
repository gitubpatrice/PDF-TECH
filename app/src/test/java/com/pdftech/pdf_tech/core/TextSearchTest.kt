package com.pdftech.pdf_tech.core

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class TextSearchTest {
    @Test
    fun `neither case nor accents matter, on either side`() {
        assertThat(TextSearch("releve d'ete").isIn("Relevé d'été.pdf")).isTrue()
        assertThat(TextSearch("Relevé").isIn("RELEVE.PDF")).isTrue()
        // Un nom venu d'un Mac porte ses accents à part.
        assertThat(TextSearch("relevé").isIn("Releve\u0301.pdf")).isTrue()
    }

    @Test
    fun `the spaces around what is searched do not count, the others do`() {
        assertThat(TextSearch(" bail ").isIn("Contrat de bail.pdf")).isTrue()
        assertThat(TextSearch("de  bail").isIn("Contrat de bail.pdf")).isFalse()
    }

    @Test
    fun `what is not there is not found`() = assertThat(TextSearch("facture").isIn("Contrat.pdf")).isFalse()
}
