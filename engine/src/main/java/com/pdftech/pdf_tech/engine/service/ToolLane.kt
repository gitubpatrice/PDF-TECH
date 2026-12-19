package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.JobStage
import com.pdftech.pdf_tech.engine.client.exhaustsEngine
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.document.PdfBoxCaches
import com.pdftech.pdf_tech.engine.job.DocumentTask
import com.pdftech.pdf_tech.engine.job.DocumentWork

/**
 * Dit, de chaque demande, quel outil et quelle modification : un `when` exhaustif, sans branche `else` (R-07). Il
 * n'exécute rien : toute demande qui modifie un document passe par sa [DocumentTask], qui le juge avant l'outil. La
 * politique d'un outil qui construit un document neuf viendra avec le premier d'entre eux (phase 6).
 */
internal fun interface ToolDispatcher {
    fun route(request: ToolRequest<*>): DocumentWork
}

/**
 * La voie « outil » (§3) : une tâche à la fois, sur le fil unique du processus ([EngineRuntime.toolThread]), pour que
 * deux outils lourds ne se disputent pas le tas d'un processus borné. Rien d'un document n'y reste à la tâche suivante
 * ([PdfBoxCaches]), sauf celui d'une session analysée, oublié à sa libération ([EngineRuntime.forgetDocuments]) : un
 * manque de mémoire y vient du document de la tâche, et le dit (D-060, F1 à F4). Elle lit l'étape de la tâche (R-12) :
 * `check` rend les termes du plan, `run` la valeur de l'outil.
 *
 * Une fin qui épuise le moteur (un tas épuisé) fait arrêter `:pdf` par le client, à la réception (§3). D'ici là, le
 * processus ne commence plus rien ([EngineRuntime.isExhausted]) : chaque tâche qui suit finit en `EngineStopped`, comme
 * si `:pdf` était déjà mort, et aucune ne rend d'issue d'un processus épuisé (D-061, E4). [onExhausted] est appelé à
 * cette fin, une fois : il fait arrêter `:pdf` par lui-même, au cas où le client ne le ferait pas.
 */
internal class ToolLane(private val dispatcher: ToolDispatcher, private val onExhausted: () -> Unit) {
    fun submit(job: RunningJob) = EngineRuntime.toolThread.execute {
        try {
            when {
                EngineRuntime.isExhausted -> job.finish(JobEnd.Failed(Failure.EngineStopped))
                // Annulée pendant qu'elle attendait, elle est déjà finie (RunningJob.cancel).
                job.begin() -> {
                    val end = settle(job, if (job.isCancelled) JobEnd.Cancelled else execute(job))
                    if (end.exhaustsEngine && EngineRuntime.exhaust()) onExhausted()
                    job.finish(end)
                }
            }
        } finally {
            EngineRuntime.forgetDocuments()
        }
    }

    /**
     * Une tâche annulée finit en `Cancelled`, même si une bibliothèque a avalé l'annulation : personne n'attend sa
     * valeur. Sauf sur un tas épuisé, que le client doit apprendre pour arrêter `:pdf` (§3).
     */
    private fun settle(job: RunningJob, end: JobEnd): JobEnd =
        if (job.isCancelled && !end.exhaustsEngine) JobEnd.Cancelled else end

    /** L'issue de [job] : ce que rend son étape, ou ce qu'elle a levé changé en issue ([endingIn], R-22). */
    private fun execute(job: RunningJob): JobEnd = endingIn({ it }) {
        val task = DocumentTask(dispatcher.route(job.request), job)
        when (val stage = job.stage) {
            JobStage.Check -> task.check().toEnd { JobEnd.Planned(it.terms, it.fingerprint) }
            is JobStage.Run -> task.run(stage.seen, stage.fingerprint, stage.consented).toEnd(JobEnd::Done)
        }
    }

    private fun <T> Outcome<T>.toEnd(done: (T) -> JobEnd): JobEnd = when (this) {
        is Outcome.Done -> done(value)
        is Outcome.Refused -> JobEnd.Refused(reasons)
        is Outcome.Failed -> JobEnd.Failed(failure)
    }
}
