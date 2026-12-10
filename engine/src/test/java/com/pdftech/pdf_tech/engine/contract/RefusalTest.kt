package com.pdftech.pdf_tech.engine.contract

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Un refus dit ce qui le fonde : la place qui manque n'est jamais nulle (R-20, D-057). */
class RefusalTest {
    @Test
    fun `the room missing is always some room`() {
        assertThrows<IllegalArgumentException> { Refusal.NotEnoughSpace(0) }
        assertThrows<IllegalArgumentException> { Refusal.NotEnoughSpace(-1) }

        assertThat(Refusal.NotEnoughSpace(1).missingBytes).isEqualTo(1)
    }
}
