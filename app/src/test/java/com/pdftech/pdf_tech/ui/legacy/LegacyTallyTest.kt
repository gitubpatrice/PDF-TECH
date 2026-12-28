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
    private val tally = LegacyTally()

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

    @Test
    fun `rien de fait, rien à dire`() {
        assertThat(tally.report()).isEqualTo(LegacyReport())
    }

    @Test
    fun `seul un problème qui vaut pour tous arrête`() {
        for (problem in PublishProblem.entries) {
            val isBlocked = LegacyTally().apply { add(refused(problem)) }.isBlocked
            val isForAll = problem in setOf(PublishProblem.NoRoom, PublishProblem.AccessLost, PublishProblem.DestinationMissing)
            assertThat(isBlocked).isEqualTo(isForAll)
        }
        assertThat(tally.apply { add(LegacyMove.Copied) }.isBlocked).isFalse()
    }

    private fun refused(problem: PublishProblem) = LegacyMove.Refused(NotPublished(problem, left = emptyList()))
}
