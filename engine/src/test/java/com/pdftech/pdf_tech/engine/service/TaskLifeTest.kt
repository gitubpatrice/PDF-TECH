package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Le cœur commun des tâches du service (D-062, D.2.2) : une seule fin, et qui la dit. */
class TaskLifeTest {
    private val life = TaskLife()

    @Test
    fun `cancelled while it waits, it ends at once and never begins`() {
        assertThat(life.cancel()).isTrue()

        assertThat(life.hasEnded).isTrue()
        assertThat(life.begin()).isFalse()
        assertThat(life.end()).isFalse()
    }

    @Test
    fun `cancelled while it runs, it ends by itself`() {
        life.begin()
        life.checkpoint()

        assertThat(life.cancel()).isFalse()

        assertThat(life.hasEnded).isFalse()
        repeat(2) { assertThrows<JobCancelledException> { life.checkpoint() } }
        assertThat(life.end()).isTrue()
    }

    @Test
    fun `ends once whoever ends it`() {
        life.begin()

        assertThat(life.end()).isTrue()

        assertThat(life.end()).isFalse()
        assertThat(life.cancel()).isFalse()
    }

    @Test
    fun `refused before it begins, it ends`() {
        assertThat(life.end()).isTrue()

        assertThat(life.begin()).isFalse()
    }
}
