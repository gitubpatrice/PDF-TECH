package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.service.JobTable.Admission
import org.junit.jupiter.api.Test

class JobTableTest {
    private val table = JobTable(maxMarks = 2)

    private class FakeJob(override val id: Long) : JobTable.Entry {
        var cancelled = false

        override fun cancel() {
            cancelled = true
        }
    }

    @Test
    fun `a job is admitted, and cancelling it raises its flag`() {
        val job = FakeJob(1)

        assertThat(table.admit(job)).isEqualTo(Admission.ADMITTED)
        table.cancel(1)

        assertThat(job.cancelled).isTrue()
    }

    @Test
    fun `a cancel that arrives before its start stops the job from starting`() {
        table.cancel(7)

        assertThat(table.admit(FakeJob(7))).isEqualTo(Admission.CANCELLED_BEFORE)
    }

    @Test
    fun `the mark of an early cancel is read once`() {
        table.cancel(7)
        table.admit(FakeJob(7))

        assertThat(table.admit(FakeJob(7))).isEqualTo(Admission.ADMITTED)
    }

    @Test
    fun `cancelling twice is cancelling once`() {
        table.cancel(7)
        table.cancel(7)

        assertThat(table.admit(FakeJob(7))).isEqualTo(Admission.CANCELLED_BEFORE)
        assertThat(table.admit(FakeJob(7))).isEqualTo(Admission.ADMITTED)
    }

    @Test
    fun `a second job under a running id is refused`() {
        table.admit(FakeJob(3))

        assertThat(table.admit(FakeJob(3))).isEqualTo(Admission.DUPLICATE)
    }

    @Test
    fun `marks never read are bounded, the oldest forgotten first`() {
        table.cancel(1)
        table.cancel(2)
        table.cancel(3)

        assertThat(table.admit(FakeJob(1))).isEqualTo(Admission.ADMITTED)
        assertThat(table.admit(FakeJob(2))).isEqualTo(Admission.CANCELLED_BEFORE)
        assertThat(table.admit(FakeJob(3))).isEqualTo(Admission.CANCELLED_BEFORE)
    }

    @Test
    fun `a finished job leaves only a mark to a late cancel`() {
        val job = FakeJob(4)
        table.admit(job)
        table.remove(job)

        table.cancel(4)

        assertThat(job.cancelled).isFalse()
        assertThat(table.admit(FakeJob(4))).isEqualTo(Admission.CANCELLED_BEFORE)
    }

    @Test
    fun `removing a job does not remove another under its id`() {
        val first = FakeJob(5)
        table.admit(first)
        table.remove(FakeJob(5))

        table.cancel(5)

        assertThat(first.cancelled).isTrue()
    }
}
