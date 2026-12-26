package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.client.ISessionTaskListener
import com.pdftech.pdf_tech.engine.client.SessionDemand
import com.pdftech.pdf_tech.engine.client.SessionPart
import com.pdftech.pdf_tech.engine.client.SessionTaskEnd
import com.pdftech.pdf_tech.engine.client.SessionTaskRequest
import com.pdftech.pdf_tech.engine.client.TaskEnd
import com.pdftech.pdf_tech.engine.client.TaskPart
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.job.JobCancelledException

/**
 * Les tâches d'une session (D-062, D.2.3) : une de chaque sorte, qui avancent tour à tour sur son fil. Chaque passage ([post])
 * fait un pas ([step]), et remet la tâche au bout de la file ; [MAX_IN_FLIGHT] morceaux envoyés sans accusé, elle se suspend,
 * sans retenir le fil, jusqu'au prochain accusé. Le client sait toujours comment une tâche a fini, et une fois.
 *
 * Un seul verrou couvre l'état des tâches, leurs accusés, leur annulation, l'admission et la fermeture : un accusé ou une
 * annulation qui croise la suspension ne se perd pas. Aucun appel à l'appli ne part sous ce verrou.
 */
internal class SessionTasks(
    private val workOf: (SessionDemand) -> SessionWork,
    private val step: (SessionWork, checkpoint: () -> Unit) -> SessionStep,
    private val post: (Runnable) -> Unit,
) {
    private enum class State { QUEUED, RUNNING, SUSPENDED, ENDED }

    private class Task(val request: SessionTaskRequest, val work: SessionWork, val listener: ISessionTaskListener) {
        val id get() = request.id
        var state = State.QUEUED
        var inFlight = 0

        // Lue aussi par le point d'annulation, hors du verrou.
        @Volatile
        var cancelled = false

        /** Dit sa fin au client ; jamais sous le verrou. */
        fun say(end: SessionTaskEnd) {
            sent { listener.finished(TaskEnd(end)) }
        }
    }

    private val lock = Any()
    private val tasks = mutableMapOf<Long, Task>()

    @Volatile
    private var closed = false

    /**
     * Met [request] en file ; [listener] en reçoit les morceaux, puis la fin. Elle annule et remplace la tâche de sa sorte : le
     * client n'en demande une que s'il n'attend plus l'autre, mais le Binder n'ordonne pas l'annulation (`oneway`) et la
     * demande qui la suit. Un identifiant déjà pris est une erreur du client.
     */
    fun start(request: SessionTaskRequest, listener: ISessionTaskListener) {
        val task = Task(request, workOf(request.demand), listener)
        var replaced = emptyList<Task>()
        val refusal = synchronized(lock) {
            when {
                closed -> SessionTaskEnd.Unavailable
                task.id in tasks -> SessionTaskEnd.Failed(Failure.Internal)
                else -> {
                    replaced = tasks.values.filter { it.request.demand::class == request.demand::class }
                        .onEach { it.cancelled = true }
                        .filter(::endedIdle)
                    tasks[task.id] = task
                    queue(task)
                    null
                }
            }
        }
        replaced.forEach { it.say(SessionTaskEnd.Cancelled) }
        refusal?.let(task::say)
    }

    /** Annule la tâche [id] : en cours, elle finit à son prochain point d'annulation ; sinon aussitôt. */
    fun cancel(id: Long) {
        val ended = synchronized(lock) { tasks[id]?.also { it.cancelled = true }?.takeIf(::endedIdle) }
        ended?.say(SessionTaskEnd.Cancelled)
    }

    /** L'appli a employé un morceau de la tâche [id]. */
    fun acknowledge(id: Long) {
        synchronized(lock) {
            tasks[id]?.let { task ->
                task.inFlight--
                if (task.state == State.SUSPENDED) queue(task)
            }
        }
    }

    /**
     * La session se ferme : plus rien ne commence, et chaque tâche finit en `Unavailable`, celle qui tourne à son prochain
     * point d'annulation. Plus rien n'est posté ensuite : la libération, que la session poste après, passe la dernière.
     */
    fun close() {
        val idle = synchronized(lock) {
            closed = true
            tasks.values.toList().filter(::endedIdle)
        }
        idle.forEach { it.say(SessionTaskEnd.Unavailable) }
    }

    /** Un pas de [task], sur le fil de la session, si elle n'a pas fini en l'attendant. */
    private fun advance(task: Task) {
        synchronized(lock) {
            if (task.state != State.QUEUED) return
            task.state = State.RUNNING
        }
        val reached = when (val done = step(task.work) { if (task.cancelled || closed) throw JobCancelledException() }) {
            is SessionStep.Partial -> send(task, done.part)
            is SessionStep.Ended -> done.end
        }
        settle(task, reached)?.let(task::say)
    }

    /** Envoie [part] ; la fin de [task] s'il ne part pas : un résultat à trou ne passe pas pour entier. */
    private fun send(task: Task, part: SessionPart): SessionTaskEnd? {
        // Compté avant l'envoi : son accusé peut arriver avant que l'envoi rende la main.
        synchronized(lock) { task.inFlight++ }
        return if (sent { task.listener.partial(TaskPart(part)) }) null else SessionTaskEnd.Failed(Failure.Internal)
    }

    /** Ce que devient [task] après un pas, qui l'a menée à [reached], ou à rien : sa fin, la file, ou la suspension. */
    private fun settle(task: Task, reached: SessionTaskEnd?): SessionTaskEnd? = synchronized(lock) {
        val end = when {
            task.cancelled -> SessionTaskEnd.Cancelled
            closed -> reached ?: SessionTaskEnd.Unavailable
            else -> reached
        }
        when {
            end != null -> leave(task)
            task.inFlight < MAX_IN_FLIGHT -> queue(task)
            else -> task.state = State.SUSPENDED
        }
        end
    }

    /** Finit [task] si elle ne tourne pas ; faux si elle tourne, et finira d'elle-même. Sous le verrou. */
    private fun endedIdle(task: Task): Boolean = (task.state != State.RUNNING).also { idle -> if (idle) leave(task) }

    private fun leave(task: Task) {
        task.state = State.ENDED
        tasks -= task.id
    }

    /** Remet [task] au bout de la file du fil de la session. Sous le verrou. */
    private fun queue(task: Task) {
        task.state = State.QUEUED
        post { advance(task) }
    }

    companion object {
        /** Les morceaux d'une tâche que l'appli n'a pas accusés ([TaskPart.MAX_BYTES]). */
        const val MAX_IN_FLIGHT = 4
    }
}
