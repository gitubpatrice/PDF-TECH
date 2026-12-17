package com.pdftech.pdf_tech.engine.service

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Les places des sessions du processus (D-062, B3) : au plus [capacity]. Une place se rend à la libération d'une
 * session, pas à sa fermeture : un document fermé tient sa mémoire jusqu'à ce que `:pdf` l'ait rendu (B8).
 *
 * Une ouverture qui ne trouve pas de place attend qu'une se rende, au lieu d'être refusée : la fermeture d'une session
 * (`ISession.close`, `oneway`) et l'ouverture qui la suit (`IEngineService.openSession`) passent par deux binders, que
 * le Binder n'ordonne pas entre eux. L'appli qui ferme puis ouvre n'est donc pas refusée ; celle qui ouvre une session
 * de trop l'est au bout de l'attente.
 */
internal class SessionSlots(private val capacity: Int) {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var taken = 0

    /**
     * Prend une place. Toutes prises, attend qu'une se rende, au plus [waitMillis], et tant que [cancelled] ne dit pas
     * l'ouverture annulée ([wake]). Faux sans place.
     */
    fun take(waitMillis: Long, cancelled: () -> Boolean): Boolean = lock.withLock {
        var left = TimeUnit.MILLISECONDS.toNanos(waitMillis)
        while (taken >= capacity && left > 0 && !cancelled()) left = changed.awaitNanos(left)
        (taken < capacity).also { free -> if (free) taken++ }
    }

    /** Rend une place prise : une ouverture qui attend la prend. */
    fun give() = lock.withLock {
        check(taken > 0) { "place rendue sans avoir été prise" }
        taken--
        changed.signalAll()
    }

    /** Une ouverture qui attend s'est annulée : celles qui attendent relisent leur annulation. */
    fun wake() = lock.withLock { changed.signalAll() }
}
