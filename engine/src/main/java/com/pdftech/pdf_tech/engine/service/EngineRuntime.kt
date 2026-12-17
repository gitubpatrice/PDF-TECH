package com.pdftech.pdf_tech.engine.service

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ce qui vaut pour tout le processus `:pdf` et survit à ses binders (D-062, A6) : Android recrée le `Service`, et son
 * binder, à chaque liaison qui suit une déliaison complète, alors que `:pdf` peut encore exécuter une tâche de l'ancien.
 * Les binders n'en sont que des façades. La table des tâches reste à chacun (D-060) : une tâche appartient au client
 * qui l'a lancée.
 *
 * Pour l'heure : le fil de la voie « outil » et l'épuisement du processus. Les sessions de la visionneuse, leur table,
 * la place analysée et le verrou de rendu y viendront (D-062, B et C).
 */
internal object EngineRuntime {
    /** Le fil de la voie « outil » ([ToolLane]) : une tâche à la fois dans le processus, quels que soient ses binders. */
    val toolThread: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "pdf-tool") }

    private val exhausted = AtomicBoolean(false)

    /**
     * Un manque de mémoire a laissé le tas de ce processus dans un état qui n'est plus sûr : rien n'y commence plus
     * (§3 ; D-061, E4), quelle que soit la voie où il est né.
     */
    val isExhausted: Boolean get() = exhausted.get()

    /** Dit le processus épuisé ; vrai la première fois seulement. */
    fun exhaust(): Boolean = exhausted.compareAndSet(false, true)
}
