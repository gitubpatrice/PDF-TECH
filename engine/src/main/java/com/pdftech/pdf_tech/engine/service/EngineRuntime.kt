package com.pdftech.pdf_tech.engine.service

import android.os.Process
import com.pdftech.pdf_tech.engine.client.Frontier
import com.pdftech.pdf_tech.engine.document.PdfBoxCaches
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

/**
 * Ce qui vaut pour tout le processus `:pdf` et survit à ses binders (D-062, A6) : Android recrée le `Service`, et son
 * binder, à chaque liaison qui suit une déliaison complète, alors que `:pdf` peut encore exécuter une tâche de l'ancien,
 * ou servir une session. Les binders n'en sont que des façades. La table des tâches reste à chacun (D-060) : une tâche
 * appartient au client qui l'a lancée.
 *
 * Le fil de la voie « outil », l'épuisement du processus, les places des sessions de la visionneuse, leur place
 * analysée et le verrou de rendu.
 */
internal object EngineRuntime {
    /** Le fil de la voie « outil » ([ToolLane]) : une tâche à la fois dans le processus, quels que soient ses binders. */
    val toolThread: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "pdf-tool") }

    /** Les places des sessions (D-062, B3) : deux au plus dans le processus. */
    val sessions = SessionSlots(Frontier.MAX_SESSIONS)

    /** La place analysée (D-062, B.4, point 3) : une session analysée au plus dans le processus. */
    val analysedPlace = AnalysedPlace()

    /**
     * Le seul verrou de PdfRenderer dans le processus (D-062) : ouvrir un document, ouvrir une page, rendre, fermer.
     * PDFium n'est pas sûr entre fils. Équitable : deux sessions qui rendent passent chacune à son tour. Il se prend
     * après celui d'une session, jamais avant.
     */
    val renderLock = ReentrantLock(true)

    private val exhausted = AtomicBoolean(false)

    /**
     * Un manque de mémoire a laissé le tas de ce processus dans un état qui n'est plus sûr : rien n'y commence plus
     * (§3 ; D-061, E4), quelle que soit la voie où il est né.
     */
    val isExhausted: Boolean get() = exhausted.get()

    /** Dit le processus épuisé ; vrai la première fois seulement. */
    fun exhaust(): Boolean = exhausted.compareAndSet(false, true)

    /**
     * Oublie ce que les documents ont laissé à PdfBox ([PdfBoxCaches]), sur le fil de la voie « outil », entre deux
     * tâches : à la fin de chaque tâche, et quand la place analysée se rend. Jamais sous une session analysée, qui lit
     * encore son document (D-062, B.4, point 11).
     */
    fun forgetDocuments() = analysedPlace.whenFree(PdfBoxCaches::clear)

    /**
     * Arrête ce processus de lui-même (§3), après le passage dans PdfRenderer en cours s'il y en a un : le verrou de
     * rendu l'attend au plus [Frontier.RENDER_MILLIS]. Le client ne connaît pas la cause d'un tel arrêt, et la marque
     * d'une session lui imputerait sa mort (D-062, A3) : elle ne nomme ainsi qu'une page qui ne rend pas la main, ce
     * que l'échéance d'un rendu conclut aussi (B.3).
     */
    fun stop() {
        // Pris ou non au bout de l'attente : le processus s'arrête, et ne le rend jamais.
        renderLock.tryLock(Frontier.RENDER_MILLIS, TimeUnit.MILLISECONDS)
        Process.killProcess(Process.myPid())
    }
}
