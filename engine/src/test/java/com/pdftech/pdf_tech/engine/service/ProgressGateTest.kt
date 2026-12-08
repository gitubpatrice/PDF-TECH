package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ProgressGateTest {
    private var now = 0L
    private val gate = ProgressGate(clock = { now }, intervalMillis = 100)

    @Test
    fun `the first unit is sent, then at most one per interval`() {
        assertThat(gate.admit(0, 10)).isTrue()
        now = 50
        assertThat(gate.admit(1, 10)).isFalse()
        now = 99
        assertThat(gate.admit(2, 10)).isFalse()
        now = 100
        assertThat(gate.admit(3, 10)).isTrue()
    }

    @Test
    fun `the last unit is always sent`() {
        assertThat(gate.admit(0, 3)).isTrue()
        assertThat(gate.admit(1, 3)).isFalse()
        assertThat(gate.admit(3, 3)).isTrue()
    }

    @Test
    fun `an empty input goes from nothing to its end at once`() {
        assertThat(gate.admit(0, 0)).isTrue()
    }

    @Test
    fun `the same unit twice is sent once`() {
        assertThat(gate.admit(2, 5)).isTrue()
        now = 1_000
        assertThat(gate.admit(2, 5)).isFalse()
    }

    @Test
    fun `a progress that goes back is a programming error`() {
        gate.admit(2, 5)

        assertThrows<IllegalStateException> { gate.admit(1, 5) }
    }

    @Test
    fun `a total that changes is a programming error`() {
        gate.admit(1, 5)

        assertThrows<IllegalStateException> { gate.admit(2, 6) }
    }

    @Test
    fun `units outside their total are a programming error`() {
        assertThrows<IllegalStateException> { gate.admit(6, 5) }
        assertThrows<IllegalStateException> { gate.admit(-1, 5) }
    }
}
