package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.exhaustsEngine
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.contract.ToolValue
import com.pdftech.pdf_tech.engine.job.InputUnavailableException
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.job.JobScope
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Donne chaque demande à son outil : un `when` exhaustif, sans branche `else` (R-07). */
internal fun interface ToolDispatcher {
    fun run(request: ToolRequest<*>, job: JobScope): Outcome<ToolValue>
}

/**
 * La voie « outil » (§3) : une tâche à la fois, sur un fil unique dans le processus, pour que deux outils lourds ne se
 * disputent pas le tas d'un processus borné.
 */
internal class ToolLane(private val dispatcher: ToolDispatcher) {
    fun submit(job: RunningJob) = thread.execute {
        // Annulée pendant qu'elle attendait, elle est déjà finie (RunningJob.cancel).
        if (job.begin()) job.finish(settle(job, if (job.isCancelled) JobEnd.Cancelled else execute(job)))
    }

    /**
     * Une tâche annulée finit en `Cancelled`, même si une bibliothèque a avalé l'annulation : personne n'attend sa
     * valeur. Sauf sur un tas épuisé, que le client doit apprendre pour arrêter `:pdf` (§3).
     */
    private fun settle(job: RunningJob, end: JobEnd): JobEnd =
        if (job.isCancelled && !end.exhaustsEngine) JobEnd.Cancelled else end

    /**
     * L'issue de [job] : ce que rend l'outil, ou ce qu'il a levé changé en issue. C'est le premier attrape-tout de la
     * liste fermée de R-22, celui de `PdfBinder.answer()` de Read Files Tech (3f474a8, `PdfService.kt:186-203`) : quoi
     * qu'un fichier piégé fasse lever aux bibliothèques, la réponse part, et l'appli vit. Ce qui ne se rattrape pas
     * (un plantage natif) arrête `:pdf`, que le client voit mourir.
     */
    // TooGenericExceptionCaught : les exceptions des bibliothèques sur un fichier hostile, toutes une issue (R-22).
    @Suppress("TooGenericExceptionCaught")
    private fun execute(job: RunningJob): JobEnd = try {
        when (val outcome = dispatcher.run(job.request, job)) {
            is Outcome.Done -> JobEnd.Done(outcome.value)
            is Outcome.Refused -> JobEnd.Refused(outcome.reasons)
            is Outcome.Failed -> JobEnd.Failed(outcome.failure)
        }
    } catch (expected: JobCancelledException) {
        JobEnd.Cancelled
    } catch (unavailable: InputUnavailableException) {
        JobEnd.Failed(Failure.InputUnavailable(unavailable.input, unavailable.problem))
    } catch (expected: OutOfMemoryError) {
        JobEnd.Failed(Failure.OutOfMemory)
    } catch (expected: StackOverflowError) {
        JobEnd.Failed(Failure.Internal)
    } catch (expected: Exception) {
        JobEnd.Failed(Failure.Internal)
    }

    private companion object {
        /**
         * Un fil pour tout le processus, quel que soit le nombre de voies : Android recrée le `Service`, et son binder,
         * à chaque liaison qui suit une déliaison, alors que `:pdf` peut encore exécuter une tâche de l'ancien.
         */
        val thread: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "pdf-tool") }
    }
}
