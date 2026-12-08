package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class JobTableTest {
    private val table = JobTable()

    private class FakeJob(override val id: Long) : JobTable.Entry {
        var cancels = 0

        override fun cancel() {
            cancels++
        }
    }

    @Test
    fun `a job is admitted, and cancelling it cancels it`() {
        val job = FakeJob(1)

        assertThat(table.admit(job)).isTrue()
        table.cancel(1)

        assertThat(job.cancels).isEqualTo(1)
    }

    @Test
    fun `a second job under an admitted id is refused, and the first one stays`() {
        val first = FakeJob(3)
        table.admit(first)

        assertThat(table.admit(FakeJob(3))).isFalse()
        table.cancel(3)

        assertThat(first.cancels).isEqualTo(1)
    }

    @Test
    fun `a cancel for an unknown id does nothing, and leaves no trace`() {
        table.cancel(7)
        val job = FakeJob(7)

        assertThat(table.admit(job)).isTrue()
        assertThat(job.cancels).isEqualTo(0)
    }

    @Test
    fun `a finished job is out of reach of a late cancel, and its id free again`() {
        val job = FakeJob(4)
        table.admit(job)
        table.remove(job)

        table.cancel(4)

        assertThat(job.cancels).isEqualTo(0)
        assertThat(table.admit(FakeJob(4))).isTrue()
    }

    @Test
    fun `removing a job does not remove another under its id`() {
        val first = FakeJob(5)
        table.admit(first)
        table.remove(FakeJob(5))

        table.cancel(5)

        assertThat(first.cancels).isEqualTo(1)
    }

    @Test
    fun `a job that ends when cancelled leaves the table from within its cancel`() {
        val job = object : JobTable.Entry {
            override val id = 6L

            override fun cancel() = table.remove(this)
        }
        table.admit(job)

        table.cancel(6)

        assertThat(table.admit(FakeJob(6))).isTrue()
    }
}
