package com.pdftech.pdf_tech.engine.contract

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Le plan et son accord (R-12, docs/03-ARCHITECTURE.md §5). */
class PlanTest {
    private val plan = Plan(
        RotatePages(InputRef(0), WorkspaceRef("w"), Rotation.QUARTER),
        PlanTerms(),
        InputFingerprint(size = 3, sha256 = "a".repeat(64)),
    )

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

    /** `run` exige de la copie qu'il exécute l'empreinte de l'entrée que `check` a jugée (D-057). */
    @Test
    fun `an accepted plan carries the fingerprint of the input that was judged`() {
        assertThat(plan.accept(emptySet()).fingerprint).isEqualTo(plan.fingerprint)
    }

    @Test
    fun `a fingerprint is a size and a lowercase SHA-256`() {
        assertThrows<IllegalArgumentException> { InputFingerprint(-1, "a".repeat(64)) }
        assertThrows<IllegalArgumentException> { InputFingerprint(0, "A".repeat(64)) }
        assertThrows<IllegalArgumentException> { InputFingerprint(0, "a".repeat(63)) }
        assertThrows<IllegalArgumentException> { InputFingerprint(0, "g".repeat(64)) }
    }

    @Test
    fun `what the screen changes after the acceptance is not what was accepted`() {
        val ticked = mutableSetOf<Consequence>(Consequence.HistoryKept)

        val accepted = plan.accept(ticked)
        ticked += Consequence.SignatureLost

        assertThat(accepted.consented).containsExactly(Consequence.HistoryKept)
    }
}
