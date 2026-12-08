package com.pdftech.pdf_tech.engine.service

/**
 * Les tâches admises par le service, qui attendent la voie ou y tournent (§3). `start` est synchrone, et le client
 * n'annule qu'après son retour : un `cancel` ne devance jamais son `start`, et celui d'une tâche inconnue vise une
 * tâche déjà finie, qu'il laisse. Annuler est idempotent.
 */
internal class JobTable {
    private val jobs = HashMap<Long, Entry>()

    /** Ce que la table sait d'une tâche : son identifiant, et comment l'annuler. */
    interface Entry {
        val id: Long

        fun cancel()
    }

    /** Faux si une tâche est déjà admise sous cet identifiant : une erreur de programmation du client. */
    @Synchronized
    fun admit(job: Entry): Boolean = jobs.putIfAbsent(job.id, job) == null

    /** Annule la tâche [id], hors du verrou : l'annulation d'une tâche en attente la finit, et l'oublie ici. */
    fun cancel(id: Long) {
        synchronized(this) { jobs[id] }?.cancel()
    }

    /** [job] est fini ; une autre tâche sous son identifiant reste. */
    @Synchronized
    fun remove(job: Entry) {
        jobs.remove(job.id, job)
    }
}
