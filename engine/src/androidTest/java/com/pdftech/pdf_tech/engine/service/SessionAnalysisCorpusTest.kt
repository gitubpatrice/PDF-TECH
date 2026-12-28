package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.RenderOnlyReason
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.SessionState
import com.pdftech.pdf_tech.engine.document.Corpus
import org.junit.Test

/**
 * Le corpus entier sous l'oracle de l'analyse (D-062, B.4, point 12) : chaque fichier de chaque part du corpus, ouvert
 * en session par le vrai `:pdf`, l'analyse demandée, finit comme le dit l'oracle ([AnalysisOracle]) sous les plafonds
 * de l'analyse en vigueur sur l'appareil, ceux du processus du test étant les siens (même appli, même tas). Jamais
 * `INTERNAL` : aucune issue de l'oracle ne l'admet. Les rangs d'un arbre irrégulier, que le corpus n'a pas, sont
 * prouvés à part ([SessionRanksTest]).
 */
internal class SessionAnalysisCorpusTest : SessionHarness(EngineService::class.java) {
    private val limits = Tools.ofThisProcess().sessionLimits.analysis

    /** Le corpus versionné : des documents analysés, des documents que PdfBox ne lit pas, et des sessions refusées. */
    @Test
    fun eachVersionedFileEndsItsAnalysisAsTheOracleSays() {
        assertOracleHolds(CorpusPart.VERSIONED, SessionState.Analysed, RenderOnlyReason.UNREADABLE.state, null)
    }

    /** Le corpus réel : des documents analysés, et le plus gros au-delà de tout plafond de l'analyse. */
    @Test
    fun eachRealFileEndsItsAnalysisAsTheOracleSays() {
        CorpusPart.REAL.assumeOnTheDevice()
        assertOracleHolds(CorpusPart.REAL, SessionState.Analysed, RenderOnlyReason.TOO_LARGE.state)
    }

    /** Chaque fichier de [part] finit son analyse comme l'oracle le dit ; l'oracle y attend au moins [covered]. */
    private fun assertOracleHolds(part: CorpusPart, vararg covered: SessionState?) {
        val expected = AnalysisOracle.files.filterKeys(part::holdsFile).mapValues { (_, facts) -> facts.expectedUnder(limits) }
        assertThat(expected.values).containsAtLeastElementsIn(covered)

        val wrong = expected.mapNotNull { (name, outcome) ->
            var refusal: Outcome<Session>? = null
            val seen = analysisOf(Corpus.file(name)) { refusal = it }
            "$name : ${seen ?: refusal}, attendu ${outcome ?: NO_SESSION}".takeIf { seen != outcome }
        }

        assertWithMessage("plafonds de l'analyse : ${limits.heapBound.map { it.ceiling }}").that(wrong).isEmpty()
    }

    private val RenderOnlyReason.state get() = SessionState.RenderOnly(this)

    private companion object {
        const val NO_SESSION = "aucune session"
    }
}
