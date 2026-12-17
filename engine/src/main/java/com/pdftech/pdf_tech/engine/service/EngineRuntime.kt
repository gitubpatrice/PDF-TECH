package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.client.Frontier
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

/**
 * Ce qui vaut pour tout le processus `:pdf` et survit à ses binders (D-062, A6) : Android recrée le `Service`, et son
 * binder, à chaque liaison qui suit une déliaison complète, alors que `:pdf` peut encore exécuter une tâche de l'ancien,
 * ou servir une session. Les binders n'en sont que des façades. La table des tâches reste à chacun (D-060) : une tâche
 * appartient au client qui l'a lancée.
 *
 * Le fil de la voie « outil », l'épuisement du processus, les places des sessions de la visionneuse et le verrou de
 * rendu. La place analysée y viendra (D-062, C1).
 */
internal object EngineRuntime {
    /** Le fil de la voie « outil » ([ToolLane]) : une tâche à la fois dans le processus, quels que soient ses binders. */
    val toolThread: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "pdf-tool") }

    /** Les places des sessions (D-062, B3) : deux au plus dans le processus. */
    val sessions = SessionSlots(Frontier.MAX_SESSIONS)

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
}
