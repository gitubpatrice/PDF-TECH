package com.pdftech.pdf_tech.engine.job

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** La progression d'une étape en millièmes, répartie entre ses phases (R-09, D-060 décision 8). */
class StepProgressTest {
    private val reported = mutableListOf<Int>()
    private val check = StepProgress.ofCheck { done, total ->
        assertThat(total).isEqualTo(StepProgress.TOTAL)
        reported += done
    }
    private val run = StepProgress.ofRun { done, total ->
        assertThat(total).isEqualTo(StepProgress.TOTAL)
        reported += done
    }

    /** Les parts mesurées sur le S9 (D-061, E3.5), en centièmes. */
    @Test
    fun `check shares its total between the copy, the opening and the measures as measured`() {
        check.finish(Phase.COPY)
        check.finish(Phase.OPEN)
        check.finish(Phase.MEASURE)

        assertThat(reported).containsExactly(10, 930, 1_000).inOrder()
    }

    /** La moyenne des deux modes ; la relecture et la recopie, dont une seule travaille, un centième chacune. */
    @Test
    fun `run shares its total between its eight phases as measured`() {
        Phase.entries.forEach(run::finish)

        assertThat(reported).containsExactly(10, 20, 640, 680, 760, 770, 850, 1_000).inOrder()
    }

    @Test
    fun `a phase reports its share in proportion to what it has done`() {
        run.advance(Phase.COPY, done = 1, total = 2)
        run.advance(Phase.MODIFY, done = 3, total = 4)

        assertThat(reported).containsExactly(10 + 5, 760 + 7).inOrder()
    }

    /** Une phase sautée se donne ainsi : la recopie d'une copie gardée, les empreintes d'une réécriture complète. */
    @Test
    fun `reaching a phase gives the phases before it their whole share`() {
        run.advance(Phase.WRITE, done = 0, total = 10)

        assertThat(reported).containsExactly(run.startOf(Phase.WRITE))
        assertThat(run.startOf(Phase.WRITE)).isEqualTo(850)
    }

    @Test
    fun `nothing goes back, and a value already reported is not reported again`() {
        run.finish(Phase.OPEN)
        run.advance(Phase.COPY, done = 1, total = 2)
        run.finish(Phase.REREAD)
        run.advance(Phase.MEASURE, done = 0, total = 5)

        assertThat(reported).containsExactly(640)
    }

    /** Les estimations du moteur (une taille, une borne) ne font pas sortir une phase de sa part. */
    @Test
    fun `a count beyond its estimate stays within its phase`() {
        run.advance(Phase.COPY, done = 3, total = 2)
        run.advance(Phase.MEASURE, done = -1, total = 2)

        assertThat(reported).containsExactly(20, 640).inOrder()
    }

    @Test
    fun `an empty total gives the whole phase`() {
        run.advance(Phase.MODIFY, done = 0, total = 0)

        assertThat(reported).containsExactly(770)
    }

    @Test
    fun `a done step reports its total once`() {
        run.advance(Phase.MODIFY, done = 1, total = 2)
        run.complete()
        run.complete()

        assertThat(reported).containsExactly(765, 1_000).inOrder()
    }

    @Test
    fun `a phase outside the step is a programming error`() {
        assertThrows<IllegalStateException> { check.finish(Phase.REREAD) }
        assertThrows<IllegalStateException> { check.advance(Phase.WRITE, done = 1, total = 2) }
    }
}
