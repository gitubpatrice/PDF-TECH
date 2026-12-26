package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Le point d'annulation qu'un document de session garde d'une opération à l'autre (D-062, conception de B.4, point 7). */
class CheckpointSlotTest {
    private val slot = CheckpointSlot()

    @Test
    fun `a read outside any operation is an error of the engine`() {
        assertThrows<IllegalStateException> { slot.check() }
    }

    @Test
    fun `an operation's checkpoint is the one called, and its block gives its value`() {
        var calls = 0

        val value = slot.during({ calls++ }) {
            repeat(TWICE) { slot.check() }
            VALUE
        }

        assertThat(value).isEqualTo(VALUE)
        assertThat(calls).isEqualTo(TWICE)
    }

    @Test
    fun `the checkpoint is taken away when its operation returns`() {
        slot.during({}) {}

        assertThrows<IllegalStateException> { slot.check() }
    }

    @Test
    fun `the checkpoint is taken away when its operation throws, and the exception goes through`() {
        assertThrows<Cancelled> { slot.during({}) { throw Cancelled() } }

        assertThrows<IllegalStateException> { slot.check() }
    }

    @Test
    fun `the cancellation of the checkpoint goes through the read`() {
        assertThrows<Cancelled> { slot.during({ throw Cancelled() }) { slot.check() } }
    }

    @Test
    fun `an operation during another is refused, and the first keeps its checkpoint`() {
        var calls = 0

        slot.during({ calls++ }) {
            assertThrows<IllegalStateException> { slot.during({}) {} }
            slot.check()
        }

        assertThat(calls).isEqualTo(1)
    }

    /** Une annulation, comme celle que lève le point d'une tâche. */
    private class Cancelled : RuntimeException()

    private companion object {
        const val TWICE = 2
        const val VALUE = "lu"
    }
}
