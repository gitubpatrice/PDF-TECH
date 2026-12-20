package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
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

    @Test
    fun `while an opening holds the lane no tool task starts, session tasks do, and the tools run once it is released`() {
        val hold = thread.hold()
        val tool = CountDownLatch(1)
        thread.execute {
            ran += "outil"
            tool.countDown()
        }
        val session = CountDownLatch(1)
        thread.executeFirst {
            ran += "session"
            session.countDown()
        }

        assertThat(session.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue()
        // La voie libre, l'outil commencerait aussitôt la tâche de session finie, sur le même fil.
        assertThat(tool.await(HELD_MILLIS, TimeUnit.MILLISECONDS)).isFalse()
        hold.close()

        assertThat(tool.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue()
        assertThat(ran).containsExactly("session", "outil").inOrder()
    }

    @Test
    fun `the lane stays held until every opening that holds it releases it`() {
        val first = thread.hold()
        val second = thread.hold()
        val tool = CountDownLatch(1)
        thread.execute { tool.countDown() }

        first.close()
        assertThat(tool.await(HELD_MILLIS, TimeUnit.MILLISECONDS)).isFalse()
        second.close()

        assertThat(tool.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue()
    }

    @Test
    fun `a hold is released once`() {
        val hold = thread.hold()
        hold.close()

        assertThrows<IllegalStateException> { hold.close() }
        drained()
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

        /** Ce qu'un outil que rien ne retient met, au plus, à commencer sur un fil qui l'attend : largement. */
        const val HELD_MILLIS = 300L
    }
}
