package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Les tailles saturées ([plusSaturated], [timesSaturated]) : arrêtées au plus grand `Long`, jamais négatives. */
class SaturatingTest {

    @Test
    fun `sums and products stop at the largest Long instead of overflowing`() {
        assertThat(Long.MAX_VALUE plusSaturated 1L).isEqualTo(Long.MAX_VALUE)
        assertThat((Long.MAX_VALUE - 1) plusSaturated 1L).isEqualTo(Long.MAX_VALUE)
        assertThat(2L plusSaturated 3L).isEqualTo(5L)
        assertThat(Long.MAX_VALUE timesSaturated 2L).isEqualTo(Long.MAX_VALUE)
        assertThat((Long.MAX_VALUE / 2 + 1) timesSaturated 2L).isEqualTo(Long.MAX_VALUE)
        assertThat((Long.MAX_VALUE / 2) timesSaturated 2L).isEqualTo(Long.MAX_VALUE - 1)
        assertThat(Long.MAX_VALUE timesSaturated 0L).isEqualTo(0L)
        assertThat(0L timesSaturated Long.MAX_VALUE).isEqualTo(0L)
    }

    /** Une taille négative, saturée, ferait refuser faute de place un document qui tient : c'est un défaut, qui lève. */
    @Test
    fun `a negative size is a programming error`() {
        assertThrows<IllegalArgumentException> { 1L plusSaturated -1L }
        assertThrows<IllegalArgumentException> { -1L plusSaturated 1L }
        assertThrows<IllegalArgumentException> { 1L timesSaturated -1L }
        assertThrows<IllegalArgumentException> { -1L timesSaturated 1L }
    }
}
