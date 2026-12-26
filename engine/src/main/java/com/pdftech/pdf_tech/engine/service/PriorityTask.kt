package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.document.PdfBoxCaches
import com.pdftech.pdf_tech.engine.document.meansOutOfMemory
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import java.util.concurrent.CountDownLatch

/**
 * Un travail d'une session de la visionneuse sur la voie « outil » (D-062, B.5, points 4 et 5) : sa sonde de
 * chiffrement, sa copie réécrite. Il passe avant les tâches en file au bout ([ToolThread.executeFirst]), et le fil de
 * la session attend sa fin ([await]).
 *
 * Comme une tâche d'outil ([ToolLane]) : rien ne commence dans un processus épuisé, un tas épuisé pendant le travail
 * épuise le processus avant que la voie reprenne la tâche suivante, et ce que son document a laissé à PdfBox s'oublie
 * à sa fin. En file, [cancel] le finit sans qu'il tourne, et réveille l'attente. En cours, la session
 * attend sa fin, pas seulement l'annulation, que son point d'annulation hâte : une boucle de PdfBox sans point
 * d'annulation laisse l'ouverture sans fin, et le chien de garde d'une ouverture abandonnée (B.1) arrête `:pdf`. La
 * session ne se libère donc jamais pendant qu'il tourne.
 */
internal class PriorityTask<T>(private val work: () -> T) {
    private val life = TaskLife()
    private val ended = CountDownLatch(1)

    // Écrit sur le fil de la voie avant que [ended] s'ouvre, lu ensuite par le fil qui l'attend : la porte ordonne les
    // deux accès.
    private var end: End<T>? = null

    /** Le met en file, avant les tâches au bout ; [cancel] peut l'avoir déjà fini. */
    fun submit() = EngineRuntime.toolThread.executeFirst(::run)

    /** Le finit sans qu'il tourne s'il est encore en file ; sans effet sinon. */
    fun cancel() {
        if (life.cancel()) ended.countDown()
    }

    /**
     * Attend sa fin, et rend la valeur du travail ; ce que le travail a levé repart d'ici, tel quel.
     *
     * @throws JobCancelledException annulé en file : il n'a pas tourné.
     * @throws ExhaustedEngineException le processus était épuisé à son tour : il n'a pas tourné.
     */
    fun await(): T {
        ended.await()
        return when (val reached = end) {
            null -> throw JobCancelledException()
            is End.Returned -> reached.value
            is End.Threw -> throw reached.thrown
        }
    }

    /** Sur le fil de la voie. */
    // TooGenericExceptionCaught : rien n'est avalé, ce que lève le travail repart sur le fil qui l'attend (R-22).
    @Suppress("TooGenericExceptionCaught")
    private fun run() {
        if (!life.begin()) return
        try {
            end = if (EngineRuntime.isExhausted) End.Threw(ExhaustedEngineException()) else End.Returned(work())
        } catch (thrown: Throwable) {
            // Le tas épuisé l'est ici d'abord, sur le fil de la voie : la tâche qui suit n'y commence pas (D-062, B.5.2).
            if (thrown.meansOutOfMemory()) EngineRuntime.exhaust()
            end = End.Threw(thrown)
        } finally {
            PdfBoxCaches.clear()
            life.end()
            ended.countDown()
        }
    }

    /** Ce qu'a donné le travail : sa valeur, ou ce qu'il a levé. */
    private sealed interface End<out T> {
        class Returned<T>(val value: T) : End<T>

        class Threw(val thrown: Throwable) : End<Nothing>
    }
}
