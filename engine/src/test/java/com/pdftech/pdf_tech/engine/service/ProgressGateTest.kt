package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** La porte de la progression d'une tâche (R-09, §4) : son contrat, l'intervalle, et ce qu'elle retient. */
class ProgressGateTest {
    private var now = 0L
    private val sent = mutableListOf<Int>()
    private val pending = mutableListOf<Pair<Long, () -> Unit>>()
    private val time = object : ServiceTime {
        override fun now() = now

        override fun later(delayMillis: Long, action: () -> Unit) {
            pending += delayMillis to action
        }
    }
    private val gate = ProgressGate(time, send = { done, _ -> sent += done }, intervalMillis = 100)

    @Test
    fun `the first unit is sent, then at most one per interval`() {
        gate.offer(0, 10)
        now = 50
        gate.offer(1, 10)
        now = 99
        gate.offer(2, 10)
        now = 100
        gate.offer(3, 10)
        meetAll()

        assertThat(sent).containsExactly(0, 3).inOrder()
    }

    @Test
    fun `the last unit is always sent`() {
        gate.offer(0, 3)
        gate.offer(1, 3)
        gate.offer(3, 3)
        meetAll()

        assertThat(sent).containsExactly(0, 3).inOrder()
    }

    @Test
    fun `an empty input goes from nothing to its end at once`() {
        gate.offer(0, 0)

        assertThat(sent).containsExactly(0)
    }

    @Test
    fun `the same unit twice is sent once`() {
        gate.offer(2, 5)
        now = 1_000
        gate.offer(2, 5)

        assertThat(sent).containsExactly(2)
    }

    /** Une phase finie juste avant une longue : l'appli la voit à la fin de l'intervalle, sans attendre la suivante. */
    @Test
    fun `a unit held back by the interval is sent at its end`() {
        gate.offer(0, 10)
        now = 30
        gate.offer(4, 10)

        assertThat(sent).containsExactly(0)
        assertThat(pending.map { it.first }).containsExactly(70L)
        now = 100
        meetAll()
        assertThat(sent).containsExactly(0, 4).inOrder()
    }

    @Test
    fun `units held back in one interval are sent once, as the latest`() {
        gate.offer(0, 10)
        now = 30
        gate.offer(4, 10)
        now = 60
        gate.offer(5, 10)

        assertThat(pending).hasSize(1)
        now = 100
        meetAll()
        assertThat(sent).containsExactly(0, 5).inOrder()
    }

    /** Un envoi venu avant le rendez-vous en ouvre un autre : le premier n'envoie pas avant la fin du second. */
    @Test
    fun `a meeting planned before a later send sends nothing early`() {
        gate.offer(0, 10)
        now = 50
        gate.offer(1, 10)
        now = 100
        gate.offer(2, 10)
        now = 101
        gate.offer(3, 10)

        now = 102
        pending.removeAt(0).second()
        assertThat(sent).containsExactly(0, 2).inOrder()
        now = 200
        meetAll()
        assertThat(sent).containsExactly(0, 2, 3).inOrder()
    }

    /** L'issue de la tâche suit la fermeture : ce qui était retenu n'y ajoute rien, et rien ne part plus. */
    @Test
    fun `nothing is sent once the gate is closed`() {
        gate.offer(0, 10)
        now = 50
        gate.offer(1, 10)

        gate.close()
        gate.offer(10, 10)
        now = 100
        meetAll()

        assertThat(sent).containsExactly(0)
    }

    @Test
    fun `a progress that goes back is a programming error`() {
        gate.offer(2, 5)

        assertThrows<IllegalStateException> { gate.offer(1, 5) }
    }

    @Test
    fun `a total that changes is a programming error`() {
        gate.offer(1, 5)

        assertThrows<IllegalStateException> { gate.offer(2, 6) }
    }

    @Test
    fun `units outside their total are a programming error`() {
        assertThrows<IllegalStateException> { gate.offer(6, 5) }
        assertThrows<IllegalStateException> { gate.offer(-1, 5) }
    }

    /** Les rendez-vous de la porte, tenus dans l'ordre où elle les a pris. */
    private fun meetAll() {
        while (pending.isNotEmpty()) pending.removeAt(0).second()
    }
}
