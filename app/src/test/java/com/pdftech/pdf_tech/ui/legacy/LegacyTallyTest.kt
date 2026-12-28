package com.pdftech.pdf_tech.ui.legacy

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.quantityText
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.legacy.LegacyMove
import com.pdftech.pdf_tech.data.outputs.PublishProblem
import com.pdftech.pdf_tech.data.outputs.PublishResult.NotPublished
import org.junit.jupiter.api.Test

/** Le bilan d'un déplacement : ce qu'il dit, et ce qui l'arrête (D-065, C4). */
class LegacyTallyTest {
    private val tally = LegacyTally(total = 5)

    @Test
    fun `chaque issue est comptée à part`() {
        listOf(LegacyMove.Moved, LegacyMove.Moved, LegacyMove.Copied, refused(PublishProblem.Other)).forEach(tally::add)

        val report = tally.report()

        assertThat(report.done).containsExactly(quantityText(R.plurals.legacy_moved, 2))
        assertThat(report.problem).containsExactly(
            quantityText(R.plurals.legacy_copied, 1),
            quantityText(R.plurals.legacy_refused, 1),
            uiText(R.string.publish_other),
        ).inOrder()
    }

    /** « 1 document n'a pas pu être déplacé » mentirait : aucun des suivants ne l'a été non plus. */
    @Test
    fun `arrêté, tous ceux qui n'ont pas bougé sont comptés`() {
        listOf(LegacyMove.Moved, LegacyMove.Copied, refused(PublishProblem.NoRoom)).forEach(tally::add)

        assertThat(tally.report().problem).contains(quantityText(R.plurals.legacy_refused, 3))
    }

    @Test
    fun `ce que chaque refus a laissé est nommé`() {
        listOf("un.pdf", "deux.pdf").forEach { tally.add(refused(PublishProblem.Other, left = listOf(it))) }

        assertThat(tally.report().problem).contains(uiText(R.string.not_saved_left, "un.pdf, deux.pdf"))
    }

    /** Refusée deux fois, Android ne la demande plus : seul l'utilisateur peut encore l'accorder. */
    @Test
    fun `un accès refusé dit où l'accorder`() {
        tally.add(refused(PublishProblem.AccessLost))

        assertThat(tally.report().problem.last()).isEqualTo(uiText(R.string.legacy_allow_storage))
    }

    @Test
    fun `rien de fait, rien à dire`() {
        assertThat(tally.report()).isEqualTo(LegacyReport())
    }

    @Test
    fun `seul un problème qui vaut pour tous arrête`() {
        for (problem in PublishProblem.entries) {
            val isBlocked = LegacyTally(total = 1).apply { add(refused(problem)) }.isBlocked
            val isForAll = problem in setOf(PublishProblem.NoRoom, PublishProblem.AccessLost, PublishProblem.DestinationMissing)
            assertThat(isBlocked).isEqualTo(isForAll)
        }
        assertThat(tally.apply { add(LegacyMove.Copied) }.isBlocked).isFalse()
    }

    private fun refused(problem: PublishProblem, left: List<String> = emptyList()) =
        LegacyMove.Refused(NotPublished(problem, left))
}
