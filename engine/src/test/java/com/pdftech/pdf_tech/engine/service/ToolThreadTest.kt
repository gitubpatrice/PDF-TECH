package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** La file double de la voie « outil » (D-062, B.5, point 4). */
class ToolThreadTest {
    private val thread = ToolThread("voie-de-test")
    private val ran = CopyOnWriteArrayList<String>()

    @Test
    fun `session tasks pass before the tasks queued at the end, after the task in progress, each queue in its order`() {
        val inProgress = CountDownLatch(1)
        val release = CountDownLatch(1)
        thread.execute {
            ran += IN_PROGRESS
            inProgress.countDown()
            release.await()
        }
        assertThat(inProgress.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue()

        thread.execute { ran += "outil 1" }
        thread.executeFirst { ran += "session 1" }
        thread.execute { ran += "outil 2" }
        thread.executeFirst { ran += "session 2" }
        release.countDown()

        drained()
        assertThat(ran).containsExactly(IN_PROGRESS, "session 1", "session 2", "outil 1", "outil 2").inOrder()
    }

    @Test
    fun `a task given to an idle thread runs, at either end`() {
        thread.executeFirst { ran += "session" }
        drained()
        thread.execute { ran += "outil" }
        drained()

        assertThat(ran).containsExactly("session", "outil").inOrder()
    }

    /** Attend que le fil ait fini tout ce qui est en file avant une tâche mise au bout. */
    private fun drained() {
        val done = CountDownLatch(1)
        thread.execute { done.countDown() }
        assertThat(done.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue()
    }

    private companion object {
        const val IN_PROGRESS = "en cours"
        const val WAIT_SECONDS = 10L
    }
}
