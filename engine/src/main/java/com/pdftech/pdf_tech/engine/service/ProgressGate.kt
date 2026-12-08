package com.pdftech.pdf_tech.engine.service

/**
 * La progression d'une tâche avant l'envoi (R-09, §4) : monotone sur un total fixe, sinon c'est une erreur de
 * programmation ; regroupée, au plus un envoi par [intervalMillis], sauf la dernière unité, toujours envoyée. Un outil
 * peut donc la dire à chaque page sans noyer le Binder.
 */
internal class ProgressGate(
    private val clock: () -> Long,
    private val intervalMillis: Long = INTERVAL_MILLIS,
) {
    private var total = UNSET
    private var done = UNSET
    private var sentAt: Long? = null

    /** Vrai si [done] sur [total] est à envoyer maintenant. */
    fun admit(done: Int, total: Int): Boolean {
        check(total >= 0 && done in 0..total) { "progression $done sur $total" }
        check(this.total == UNSET || total == this.total) { "total changé : ${this.total} puis $total" }
        check(done >= this.done) { "progression en recul : ${this.done} puis $done" }
        if (done == this.done) return false
        this.total = total
        this.done = done
        val now = clock()
        val last = sentAt
        val due = done == total || last == null || now - last >= intervalMillis
        if (due) sentAt = now
        return due
    }

    private companion object {
        const val UNSET = -1
        const val INTERVAL_MILLIS = 100L
    }
}
