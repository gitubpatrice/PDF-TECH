package com.pdftech.pdf_tech.engine.service

import android.os.IBinder
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.ISessionTaskListener
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.SessionDemand
import com.pdftech.pdf_tech.engine.client.SessionPart
import com.pdftech.pdf_tech.engine.client.SessionTaskEnd
import com.pdftech.pdf_tech.engine.client.SessionTaskRequest
import com.pdftech.pdf_tech.engine.client.TaskEnd
import com.pdftech.pdf_tech.engine.client.TaskPart
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import org.junit.jupiter.api.Test

/**
 * Les tâches d'une session (D-062, D.2.3), leur fil joué à la main : [turn] fait un passage, et chaque croisement se choisit.
 * Le travail de la tâche `n` envoie `n` morceaux, puis finit ; un pas ne lit rien.
 */
class SessionTasksTest {
    private val queue = ArrayDeque<Runnable>()
    private val log = mutableListOf<String>()

    /** Ce qui arrive pendant le prochain pas, avant qu'il finisse. */
    private var during: () -> Unit = {}
    private val tasks: SessionTasks = SessionTasks(
        workOf = { demand ->
            when (demand) {
                is SessionDemand.Text -> CountedWork(demand.page)
                is SessionDemand.Search -> CountedWork(demand.from)
                is SessionDemand.Overlay -> CountedWork(demand.page)
            }
        },
        step = { work, checkpoint ->
            during()
            during = {}
            try {
                checkpoint()
                (work as CountedWork).next()
            } catch (expected: JobCancelledException) {
                SessionStep.Ended(SessionTaskEnd.Unavailable)
            }
        },
        post = queue::addLast,
    )

    @Test
    fun `a task sends its parts, then its end, once`() {
        start(1, parts = 2)
        turns()

        assertThat(log).containsExactly("1 morceau", "1 morceau", "1 $READ").inOrder()
    }

    @Test
    fun `two tasks take turns`() {
        start(1, parts = 2)
        search(2, parts = 2)
        turns()

        assertThat(log).containsExactly("1 morceau", "2 morceau", "1 morceau", "2 morceau", "1 $READ", "2 $READ").inOrder()
    }

    @Test
    fun `the fifth part waits for an acknowledgement, without holding the thread`() {
        start(1, parts = 5)
        turns()
        assertThat(log).hasSize(SessionTasks.MAX_IN_FLIGHT)

        tasks.acknowledge(1)
        turns()

        assertThat(log).hasSize(SessionTasks.MAX_IN_FLIGHT + 1)
    }

    /** L'accusé arrive pendant que le quatrième morceau s'envoie, avant la suspension : elle n'a pas lieu. */
    @Test
    fun `an acknowledgement that crosses the suspension is not lost`() {
        start(1, parts = SessionTasks.MAX_IN_FLIGHT)
        turns(SessionTasks.MAX_IN_FLIGHT - 1)
        onPart = { tasks.acknowledge(1) }

        turns()

        assertThat(log.last()).isEqualTo("1 $READ")
    }

    @Test
    fun `an acknowledgement does not queue a running task twice`() {
        start(1, parts = 1)
        during = { tasks.acknowledge(1) }

        turns(1)

        assertThat(queue).hasSize(1)
    }

    @Test
    fun `a waiting task is cancelled at once, and never runs`() {
        start(1, parts = 1)

        tasks.cancel(1)
        assertThat(log).containsExactly("1 $CANCELLED")
        turns()

        assertThat(log).hasSize(1)
    }

    @Test
    fun `a suspended task is cancelled at once`() {
        start(1, parts = 5)
        turns()

        tasks.cancel(1)

        assertThat(log.last()).isEqualTo("1 $CANCELLED")
    }

    /** L'annulation arrive pendant que le quatrième morceau s'envoie : la tâche ne se suspend pas pour toujours. */
    @Test
    fun `a cancellation that crosses the suspension is not lost`() {
        start(1, parts = 5)
        turns(SessionTasks.MAX_IN_FLIGHT - 1)
        onPart = { tasks.cancel(1) }

        turns()

        assertThat(log.last()).isEqualTo("1 $CANCELLED")
        assertThat(queue).isEmpty()
    }

    @Test
    fun `a running task is cancelled at its checkpoint`() {
        start(1, parts = 1)
        during = { tasks.cancel(1) }

        turns()

        assertThat(log).containsExactly("1 $CANCELLED")
    }

    @Test
    fun `an id in use is an error of the client`() {
        start(1, parts = 1)

        search(1, parts = 1)

        assertThat(log).containsExactly("1 $INTERNAL")
        turns()
        assertThat(log).containsExactly("1 $INTERNAL", "1 morceau", "1 $READ").inOrder()
    }

    /** L'annulation, `oneway`, peut arriver après la demande qui la suit : celle-ci suffit à finir l'ancienne. */
    @Test
    fun `a task replaces the one of its kind, and no other`() {
        search(1, parts = 1)
        start(2, parts = 1)

        start(3, parts = 1)

        assertThat(log).containsExactly("2 $CANCELLED")
        turns()
        assertThat(log).containsExactly("2 $CANCELLED", "1 morceau", "3 morceau", "1 $READ", "3 $READ").inOrder()
    }

    @Test
    fun `a task replaces the one of its kind that runs, at its checkpoint`() {
        start(1, parts = 1)
        during = { start(2, parts = 1) }

        turns()

        assertThat(log).containsExactly("1 $CANCELLED", "2 morceau", "2 $READ").inOrder()
    }

    @Test
    fun `closing ends a suspended task and the one that runs`() {
        search(1, parts = 5)
        turns()
        start(2, parts = 1)
        during = tasks::close

        turns()

        assertThat(log.drop(SessionTasks.MAX_IN_FLIGHT)).containsExactly("1 $UNAVAILABLE", "2 $UNAVAILABLE")
        assertThat(queue).isEmpty()
    }

    @Test
    fun `closing ends a waiting task`() {
        start(1, parts = 1)

        tasks.close()
        turns()

        assertThat(log).containsExactly("1 $UNAVAILABLE")
    }

    /**
     * La fermeture arrive pendant que le morceau s'envoie, après le dernier point d'annulation du pas : la tâche finit dans ce
     * tour-là, car un tour posté après la libération ne viendrait pas.
     */
    @Test
    fun `closing while a part leaves ends its task`() {
        start(1, parts = 5)
        onPart = tasks::close

        turns(1)

        assertThat(log).containsExactly("1 morceau", "1 $UNAVAILABLE").inOrder()
        assertThat(queue).isEmpty()
    }

    /** Le disque plein se lève en faisant de la place : l'appli doit pouvoir le dire. */
    @Test
    fun `the end of a step says what the user can act on`() {
        assertThat(sessionTaskEndOf(JobEnd.Failed(Failure.StorageFull))).isEqualTo(SessionTaskEnd.Failed(Failure.StorageFull))
        assertThat(sessionTaskEndOf(JobEnd.Refused(emptyList()))).isEqualTo(SessionTaskEnd.Failed(Failure.Internal))
        listOf(JobEnd.Cancelled, JobEnd.Failed(Failure.OutOfMemory)).forEach { end ->
            assertThat(sessionTaskEndOf(end)).isEqualTo(SessionTaskEnd.Unavailable)
        }
    }

    /** La libération passe la dernière sur le fil : une tâche postée après elle ne finirait jamais. */
    @Test
    fun `nothing is queued once closed`() {
        tasks.close()

        start(1, parts = 1)
        tasks.acknowledge(1)
        tasks.cancel(1)

        assertThat(log).containsExactly("1 $UNAVAILABLE")
        assertThat(queue).isEmpty()
    }

    /** Ce qui arrive pendant l'envoi du prochain morceau. */
    private var onPart: () -> Unit = {}

    private fun start(id: Long, parts: Int) = tasks.start(SessionTaskRequest(id, SessionDemand.Text(parts)), listener(id))

    /** Comme [start], une tâche d'une autre sorte. */
    private fun search(id: Long, parts: Int) =
        tasks.start(SessionTaskRequest(id, SessionDemand.Search("", from = parts)), listener(id))

    /** Au plus [count] passages sur le fil de la session. */
    private fun turns(count: Int = Int.MAX_VALUE) {
        var left = count
        while (left-- > 0) (queue.removeFirstOrNull() ?: return).run()
    }

    private fun listener(id: Long) = object : ISessionTaskListener {
        override fun partial(part: TaskPart) {
            val now = onPart
            onPart = {}
            now()
            log += "$id morceau"
        }

        override fun finished(end: TaskEnd) {
            log += "$id ${end.end}"
        }

        override fun asBinder(): IBinder = error("pas de Binder sous la JVM")
    }

    private class CountedWork(private var parts: Int) : SessionWork {
        fun next(): SessionStep =
            if (parts-- > 0) SessionStep.Partial(SessionPart.Words(emptyList())) else SessionStep.Ended(SessionTaskEnd.TextRead(true))

        override fun next(document: AnalysedDocument, checkpoint: () -> Unit): SessionStep = error("aucun document ici")
    }

    private companion object {
        val READ = "${SessionTaskEnd.TextRead(true)}"
        val CANCELLED = "${SessionTaskEnd.Cancelled}"
        val UNAVAILABLE = "${SessionTaskEnd.Unavailable}"
        val INTERNAL = "${SessionTaskEnd.Failed(Failure.Internal)}"
    }
}
