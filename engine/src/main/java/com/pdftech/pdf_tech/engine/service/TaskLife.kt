package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.job.JobCancelledException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Où en est une tâche du service, en attente de son fil, en cours ou finie, et l'annulation qu'on lui demande : le cœur
 * commun d'une tâche d'outil ([RunningJob]) et d'un travail de session ([PriorityTask]).
 *
 * Elle finit une fois. [cancel] et [end] rendent vrai à l'appelant qui l'a finie : lui seul dit sa fin.
 */
internal class TaskLife {
    private enum class State { WAITING, RUNNING, ENDED }

    private val state = AtomicReference(State.WAITING)
    private val cancelled = AtomicBoolean(false)

    val isCancelled: Boolean get() = cancelled.get()

    val hasEnded: Boolean get() = state.get() == State.ENDED

    /** Son fil la prend ; faux si elle a fini en attendant (annulée) : il n'y a plus rien à exécuter. */
    fun begin(): Boolean = state.compareAndSet(State.WAITING, State.RUNNING)

    /**
     * Demande son annulation : en cours, elle la lit à son prochain [checkpoint] ; en attente, elle finit aussitôt, et
     * l'appelant le dit. Idempotent.
     */
    fun cancel(): Boolean {
        cancelled.set(true)
        return state.compareAndSet(State.WAITING, State.ENDED)
    }

    /** La finit, d'où qu'elle en soit ; faux si elle l'était déjà. */
    fun end(): Boolean = state.getAndSet(State.ENDED) != State.ENDED

    /** Sort de la tâche par [JobCancelledException] si elle est annulée ; de nouveau à chaque appel. */
    fun checkpoint() {
        if (cancelled.get()) throw JobCancelledException()
    }
}
