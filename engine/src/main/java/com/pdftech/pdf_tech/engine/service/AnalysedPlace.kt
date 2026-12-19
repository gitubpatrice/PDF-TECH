package com.pdftech.pdf_tech.engine.service

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * La place analysée du processus (D-062, B.4, point 3 ; C1) : une seule session à la fois y tient un document de
 * PdfBox, que son texte, sa recherche et son calque liront. Elle se prend avant toute lecture de PdfBox, et ne se rend
 * que par son tenant, comparé par identité : une session qui ne la tient pas ne rend jamais celle d'une autre.
 *
 * Tenue par un tenant qui s'en va (sa session se ferme), elle s'attend : l'appli qui ferme une session puis en ouvre
 * une autre passe par deux binders, que le Binder n'ordonne pas entre eux (« Précisions de B.1 »), et la seconde ne
 * doit pas rester rendue seulement pour une fermeture en cours. Tenue par un tenant qui reste, elle est refusée tout
 * de suite : un second document se regarde sans analyse (`PLACE_TAKEN`).
 */
internal class AnalysedPlace {
    /** Qui tient la place : une analyse de session, qui s'en va dès que sa session n'est plus ouverte. */
    interface Holder {
        val leaving: Boolean
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var holder: Holder? = null

    /**
     * Prend la place pour [taker]. Tenue par un tenant qui s'en va, attend qu'il la rende, au plus [waitMillis], et tant
     * que [cancelled] ne dit pas l'attente annulée ([wake]). Faux si elle reste tenue.
     */
    fun take(taker: Holder, waitMillis: Long, cancelled: () -> Boolean): Boolean = lock.withLock {
        changed.awaitWhile(waitMillis, cancelled) { holder?.leaving == true }
        (holder == null).also { free -> if (free) holder = taker }
    }

    /** Rend la place, si [giver] la tient : une analyse qui attend la prend. Faux, et sans effet, sinon. */
    fun give(giver: Holder): Boolean = lock.withLock {
        (holder === giver).also { held ->
            if (held) {
                holder = null
                changed.signalAll()
            }
        }
    }

    /** Une session qui attend la place s'est fermée : celles qui attendent relisent leur annulation. */
    fun wake() = lock.withLock { changed.signalAll() }

    /**
     * Fait [action] sous le verrou de la place, si personne ne la tient : aucune analyse ne la prend pendant [action]
     * (D-062, B.4, point 11).
     */
    fun whenFree(action: () -> Unit) = lock.withLock { if (holder == null) action() }
}
