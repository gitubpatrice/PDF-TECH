package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Les places des sessions du processus (D-062, B3) : deux au plus, une ouverture attend qu'une se rende. */
class SessionSlotsTest {
    private val slots = SessionSlots(capacity = 2)
    private val never = { false }

    @Test
    fun `a free place is taken at once, up to the capacity`() {
        assertThat(slots.take(WAIT_MILLIS, never)).isTrue()
        assertThat(slots.take(WAIT_MILLIS, never)).isTrue()
    }

    @Test
    fun `a full table is refused once the wait is over`() {
        fill()

        val waited = millis { assertThat(slots.take(SHORT_MILLIS, never)).isFalse() }

        assertThat(waited).isAtLeast(SHORT_MILLIS)
    }

    @Test
    fun `an opening that waits takes the place given back`() {
        fill()
        val giver = thread {
            Thread.sleep(SHORT_MILLIS)
            slots.give()
        }

        val waited = millis { assertThat(slots.take(WAIT_MILLIS, never)).isTrue() }
        giver.join()

        assertThat(waited).isAtLeast(SHORT_MILLIS)
        assertThat(waited).isLessThan(WAIT_MILLIS)
        // La place rendue est reprise : la table est de nouveau pleine.
        assertThat(slots.take(0, never)).isFalse()
    }

    @Test
    fun `a cancelled opening stops waiting as soon as it is woken`() {
        fill()
        val cancelled = AtomicBoolean(false)
        val canceller = thread {
            Thread.sleep(SHORT_MILLIS)
            cancelled.set(true)
            slots.wake()
        }

        val waited = millis { assertThat(slots.take(WAIT_MILLIS, cancelled::get)).isFalse() }
        canceller.join()

        assertThat(waited).isLessThan(WAIT_MILLIS)
    }

    @Test
    fun `a place given back without being taken is a programming error`() {
        assertThrows<IllegalStateException> { slots.give() }
    }

    private fun fill() = repeat(2) { check(slots.take(0, never)) }

    private inline fun millis(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
    }

    private companion object {
        const val SHORT_MILLIS = 200L
        const val WAIT_MILLIS = 10_000L
    }
}
