package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.JobStage
import com.pdftech.pdf_tech.engine.client.exhaustsEngine
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.document.PdfBoxCaches
import com.pdftech.pdf_tech.engine.document.meansDiskFull
import com.pdftech.pdf_tech.engine.document.meansOutOfMemory
import com.pdftech.pdf_tech.engine.job.DocumentTask
import com.pdftech.pdf_tech.engine.job.DocumentWork
import com.pdftech.pdf_tech.engine.job.InputUnavailableException
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Dit, de chaque demande, quel outil et quelle modification : un `when` exhaustif, sans branche `else` (R-07). Il
 * n'exécute rien : toute demande qui modifie un document passe par sa [DocumentTask], qui le juge avant l'outil. La
 * politique d'un outil qui construit un document neuf viendra avec le premier d'entre eux (phase 6).
 */
internal fun interface ToolDispatcher {
    fun route(request: ToolRequest<*>): DocumentWork
}

/**
 * La voie « outil » (§3) : une tâche à la fois, sur un fil unique dans le processus, pour que deux outils lourds ne se
 * disputent pas le tas d'un processus borné. Rien d'un document n'y reste à la tâche suivante ([PdfBoxCaches]) : un
 * manque de mémoire y vient du document de la tâche, et le dit (D-060, F1 à F4). Elle lit l'étape de la tâche (R-12) :
 * `check` rend les termes du plan, `run` la valeur de l'outil.
 *
 * Une fin qui épuise le moteur (un tas épuisé) fait arrêter `:pdf` par le client, à la réception (§3). D'ici là, la
 * voie ne commence plus rien : chaque tâche qui suit finit en `EngineStopped`, comme si `:pdf` était déjà mort, et
 * aucune ne rend d'issue d'un processus épuisé (D-061, E4). [onExhausted] est appelé à cette fin, une fois : il fait
 * arrêter `:pdf` par lui-même, au cas où le client ne le ferait pas.
 */
internal class ToolLane(private val dispatcher: ToolDispatcher, private val onExhausted: () -> Unit) {
    fun submit(job: RunningJob) = thread.execute {
        try {
            when {
                exhausted -> job.finish(JobEnd.Failed(Failure.EngineStopped))
                // Annulée pendant qu'elle attendait, elle est déjà finie (RunningJob.cancel).
                job.begin() -> {
                    val end = settle(job, if (job.isCancelled) JobEnd.Cancelled else execute(job))
                    if (end.exhaustsEngine) {
                        exhausted = true
                        onExhausted()
                    }
                    job.finish(end)
                }
            }
        } finally {
            PdfBoxCaches.clear()
        }
    }

    /**
     * Une tâche annulée finit en `Cancelled`, même si une bibliothèque a avalé l'annulation : personne n'attend sa
     * valeur. Sauf sur un tas épuisé, que le client doit apprendre pour arrêter `:pdf` (§3).
     */
    private fun settle(job: RunningJob, end: JobEnd): JobEnd =
        if (job.isCancelled && !end.exhaustsEngine) JobEnd.Cancelled else end

    /**
     * L'issue de [job] : ce que rend son étape, ou ce qu'elle a levé changé en issue. C'est le premier attrape-tout de
     * la liste fermée de R-22, celui de `PdfBinder.answer()` de Read Files Tech (3f474a8, `PdfService.kt:186-203`) :
     * quoi qu'un fichier piégé fasse lever aux bibliothèques, la réponse part, et l'appli vit. Ce qui ne se rattrape pas
     * (un plantage natif) arrête `:pdf`, que le client voit mourir. Le reste est dit par [failureOf].
     */
    // TooGenericExceptionCaught : les exceptions des bibliothèques sur un fichier hostile, toutes une issue (R-22).
    @Suppress("TooGenericExceptionCaught")
    private fun execute(job: RunningJob): JobEnd = try {
        val task = DocumentTask(dispatcher.route(job.request), job)
        when (val stage = job.stage) {
            JobStage.Check -> task.check().toEnd { JobEnd.Planned(it.terms, it.fingerprint) }
            is JobStage.Run -> task.run(stage.seen, stage.fingerprint, stage.consented).toEnd(JobEnd::Done)
        }
    } catch (expected: JobCancelledException) {
        JobEnd.Cancelled
    } catch (unavailable: InputUnavailableException) {
        JobEnd.Failed(Failure.InputUnavailable(unavailable.input, unavailable.problem))
    } catch (expected: OutOfMemoryError) {
        JobEnd.Failed(Failure.OutOfMemory)
    } catch (expected: StackOverflowError) {
        // Les objets du document, que `COSWriter` ou `WrittenSize` descendent : un fichier mal formé, comme à
        // l'ouverture (`DocumentOpener.orIfMalformed`), jamais une erreur du moteur (D-061, E4).
        JobEnd.Refused(listOf(Refusal.Unreadable))
    } catch (failure: Exception) {
        JobEnd.Failed(failureOf(failure))
    }

    /**
     * L'échec que dit [thrown] : un tas épuisé sous la forme qu'Android lui donne dans `String.getBytes`
     * ([meansOutOfMemory] ; D-061, E5), qui épuise le moteur comme un `OutOfMemoryError` ; une erreur qui dit le disque
     * plein, où qu'elle soit née (copie, débordement de PdfBox, sortie), l'échec `StorageFull`, que l'utilisateur peut
     * lever (§7) ; sinon une erreur du moteur.
     */
    private fun failureOf(thrown: Exception): Failure = when {
        thrown.meansOutOfMemory() -> Failure.OutOfMemory
        thrown.meansDiskFull() -> Failure.StorageFull
        else -> Failure.Internal
    }

    private fun <T> Outcome<T>.toEnd(done: (T) -> JobEnd): JobEnd = when (this) {
        is Outcome.Done -> done(value)
        is Outcome.Refused -> JobEnd.Refused(reasons)
        is Outcome.Failed -> JobEnd.Failed(failure)
    }

    private companion object {
        /**
         * Un fil pour tout le processus, quel que soit le nombre de voies : Android recrée le `Service`, et son binder,
         * à chaque liaison qui suit une déliaison, alors que `:pdf` peut encore exécuter une tâche de l'ancien.
         */
        val thread: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "pdf-tool") }

        /** Une tâche a épuisé le moteur : rien ne commence plus dans ce processus. Lu et écrit sur [thread] seul. */
        var exhausted = false
    }
}
