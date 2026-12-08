package com.pdftech.pdf_tech.engine.contract

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Le plan et son accord (R-12, docs/03-ARCHITECTURE.md §5). */
class PlanTest {
    private val plan = Plan(RotatePages(InputRef(0), WorkspaceRef("w"), Rotation.QUARTER), PlanTerms())

    @Test
    fun `an accepted plan runs once`() {
        val accepted = plan.accept(emptySet())

        accepted.claim()

        assertThrows<IllegalStateException> { accepted.claim() }
    }

    @Test
    fun `each acceptance is a plan of its own, and consent may exceed the terms`() {
        plan.accept(emptySet()).claim()

        val again = plan.accept(setOf(Consequence.HistoryKept))

        again.claim()
        assertThat(again.seen).isEqualTo(PlanTerms())
        assertThat(again.consented).containsExactly(Consequence.HistoryKept)
    }

    @Test
    fun `what the screen changes after the acceptance is not what was accepted`() {
        val ticked = mutableSetOf<Consequence>(Consequence.HistoryKept)

        val accepted = plan.accept(ticked)
        ticked += Consequence.SignatureLost

        assertThat(accepted.consented).containsExactly(Consequence.HistoryKept)
    }
}
