package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.RenderOnlyReason
import com.pdftech.pdf_tech.engine.contract.SessionState
import com.pdftech.pdf_tech.engine.document.PageTreeCases
import com.pdftech.pdf_tech.engine.document.TreeCase
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * L'identité des rangs (D-062, B.4, points 8 et 12), par `:probe` et le vrai PdfRenderer : sur un arbre régulier, la
 * session est analysée, et à chaque rang, la page que PdfRenderer ouvre est la place de même rang de `PageTree` et la
 * page que le cas a écrite ; sur un arbre irrégulier, elle ne l'est jamais, même quand toutes ses pages ont le même
 * format. La régularité de chaque cas est déclarée par son auteur ([PageTreeCases]), et la largeur d'une page dit
 * laquelle occupe un rang.
 *
 * Que PdfRenderer et `PageTree` s'accordent sur un arbre régulier est mesuré, pas démontré : sous chaque API où ce
 * test passe. Une API où il échoue ferait passer la règle en `RenderOnly(RANKS)` pour elle (point 8).
 */
internal class SessionRanksTest : SessionHarness() {
    private val folder: File by lazy { directoryOf(newWorkspace()) }

    /** PdfBox lit aussi dans ce processus, pour les places de `PageTree`. */
    @Before
    fun initPdfBox() {
        PDFBoxResourceLoader.init(context)
    }

    /** Un arbre régulier qui a des pages : analysé, chaque rang de PdfRenderer est la place de même rang. */
    @Test
    fun aRegularTreeIsAnalysedAndEachRankIsThePageOfTheSameSlot() {
        val seen = PageTreeCases.all.filterNot { it.order.isNullOrEmpty() }.map(::seen)

        assertWithMessage(seen.joinToString("\n", "\n"))
            .that(seen.filterNot { it.outcome == SessionState.Analysed && it.displayed == it.order && it.read == it.order })
            .isEmpty()
    }

    /**
     * Un arbre irrégulier, ou sans page : jamais analysé. Rendu seulement pour ses rangs, ou aucune session, quand
     * PdfRenderer lui-même n'en ouvre aucune page.
     */
    @Test
    fun anIrregularTreeOrOneWithoutPagesIsNeverAnalysed() {
        val seen = PageTreeCases.all.filter { it.order.isNullOrEmpty() }.map(::seen)

        assertWithMessage(seen.joinToString("\n", "\n"))
            .that(seen.filterNot { it.outcome == RANKS || (it.outcome == null && it.displayed.all { width -> width == null }) })
            .isEmpty()
    }

    /** Ce que donne [case] : l'issue de l'analyse de sa session (nulle sans session), et les largeurs rang par rang. */
    private fun seen(case: TreeCase): Seen {
        val file = case.write(folder)
        return Seen(case, outcomeOf(file), PageTreeCases.displayedWidths(file), PageTreeCases.slotWidths(file))
    }

    /** L'issue de l'analyse d'une session de [file], fermée et libérée avant la suivante ; nulle si elle ne s'ouvre pas. */
    private fun outcomeOf(file: File): SessionState? {
        val opening = openOutcome(opener(file), analysis = true)
        if (opening !is Outcome.Done) return null
        val outcome = analysed(opening.value)
        opening.value.close()
        ended(opening.value)
        return outcome
    }

    /** Ce qu'un cas a donné : l'issue, et les largeurs que PdfRenderer ouvre (nulle s'il ne l'ouvre pas) et que lit `PageTree`. */
    private class Seen(case: TreeCase, val outcome: SessionState?, val displayed: List<Int?>, val read: List<Int>) {
        val order = case.order
        private val name = case.name

        override fun toString() = "$name : ${outcome ?: "aucune session"}, PdfRenderer $displayed, PageTree $read, écrit $order"
    }

    private companion object {
        val RANKS = SessionState.RenderOnly(RenderOnlyReason.RANKS)
    }
}
