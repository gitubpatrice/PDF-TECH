package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.job.ProgressRule

/**
 * La progression d'une tâche avant l'envoi (R-09, §4) : tenue à son contrat ([ProgressRule]) ; regroupée, au plus un
 * envoi par [intervalMillis]. Une étape peut donc la dire à chaque morceau lu sans noyer le Binder.
 *
 * La dernière unité part aussitôt. Une autre, retenue par l'intervalle, part à sa fin (un rendez-vous pris au [time]
 * du service) si rien ne l'a envoyée entre-temps : l'appli ne voit jamais une progression plus vieille que
 * l'intervalle, même quand l'étape se tait ensuite, une phase finie juste avant une longue (D-060, décision 8). Après
 * [close], plus rien ne part : l'issue de la tâche suit, et reste le dernier événement.
 *
 * La tâche l'appelle sur son fil, ses rendez-vous sur un autre : ses méthodes sont exclusives.
 */
internal class ProgressGate(
    private val time: ServiceTime,
    private val send: (done: Int, total: Int) -> Unit,
    private val intervalMillis: Long = INTERVAL_MILLIS,
) {
    private val rule = ProgressRule()
    private var sentAt: Long? = null
    private var held: Pair<Int, Int>? = null
    private var closed = false

    /** [done] sur [total], envoyé maintenant, ou retenu jusqu'à la fin de l'intervalle. */
    @Synchronized
    fun offer(done: Int, total: Int) {
        if (!rule.admit(done, total) || closed) return
        val now = time.now()
        val last = sentAt
        if (done == total || last == null || now - last >= intervalMillis) {
            sendNow(done, total, now)
        } else {
            if (held == null) time.later(last + intervalMillis - now) { flush(after = last) }
            held = done to total
        }
    }

    /** Plus rien ne part : ce qui était retenu n'ajoute rien à l'issue qui suit. */
    @Synchronized
    fun close() {
        closed = true
        held = null
    }

    /**
     * Envoie ce qui est retenu à la fin de l'intervalle ouvert par l'envoi d'[after] ; rien après [close], qui l'a
     * oublié. Un envoi venu depuis a ouvert un autre intervalle, avec son propre rendez-vous : celui-ci n'a plus rien à
     * faire.
     */
    @Synchronized
    private fun flush(after: Long) {
        val (done, total) = held ?: return
        if (sentAt == after) sendNow(done, total, time.now())
    }

    private fun sendNow(done: Int, total: Int, now: Long) {
        held = null
        sentAt = now
        send(done, total)
    }

    private companion object {
        const val INTERVAL_MILLIS = 100L
    }
}
