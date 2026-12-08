package com.pdftech.pdf_tech.engine.service

/**
 * Les tâches connues du service (§3) : admises (en file ou en cours), ou annulées avant d'arriver. Un `cancel` reçu
 * avant son `start` (deux fils du Binder) laisse une marque, que le `start` lit : la tâche ne démarre pas. Annuler est
 * idempotent. Les marques jamais lues (un `start` qui ne viendra plus) sont bornées à [maxMarks], les plus vieilles
 * oubliées d'abord.
 */
internal class JobTable(private val maxMarks: Int = MAX_MARKS) {
    private val jobs = HashMap<Long, Entry>()
    private val marks = LinkedHashSet<Long>()

    /** Ce que la table sait d'une tâche : son identifiant, et comment l'annuler. */
    interface Entry {
        val id: Long

        fun cancel()
    }

    /** Ce que devient un `start`. */
    enum class Admission { ADMITTED, CANCELLED_BEFORE, DUPLICATE }

    @Synchronized
    fun admit(job: Entry): Admission = when {
        marks.remove(job.id) -> Admission.CANCELLED_BEFORE
        job.id in jobs -> Admission.DUPLICATE
        else -> {
            jobs[job.id] = job
            Admission.ADMITTED
        }
    }

    @Synchronized
    fun cancel(id: Long) {
        val job = jobs[id]
        if (job != null) {
            job.cancel()
        } else {
            marks.remove(id)
            marks += id
            if (marks.size > maxMarks) marks.remove(marks.first())
        }
    }

    /** [job] est fini : un `cancel` qui le viserait encore ne laisse qu'une marque, bornée. */
    @Synchronized
    fun remove(job: Entry) {
        jobs.remove(job.id, job)
    }

    private companion object {
        const val MAX_MARKS = 64
    }
}
