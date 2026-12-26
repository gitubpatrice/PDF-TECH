package com.pdftech.pdf_tech.engine.measure

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.service.OracleCase
import org.junit.Test

/**
 * Le manifeste du corpus de mesure se lit au format de l'oracle ([MeasureCorpus]), partout, en CI comprise : les
 * mesures qui s'en servent ne tournent que sur demande, et un fait ajouté au format l'avait rendu illisible sans que rien
 * ne le dise (D-062, C.3.1).
 */
class MeasureCorpusTest {
    @Test
    fun itsManifestReadsInTheOraclesFormat() {
        assertThat(MeasureCorpus.cases.filter(OracleCase::writes)).isNotEmpty()
    }
}
