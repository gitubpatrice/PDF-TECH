package com.pdftech.pdf_tech.engine.job

/**
 * Le contrat d'une progression (R-09) : un total fixe, une progression monotone, jamais au-delà du total. Le contraire
 * est une erreur de programmation, qui lève [IllegalStateException] : l'issue `Internal`, sans sortie. La porte de la
 * tâche le tient pour l'étape (`service.ProgressGate`), l'adaptateur de [DocumentTask] pour l'outil (D-060, décision 8).
 */
internal class ProgressRule {
    private var total = UNSET
    private var done = UNSET

    /** Vrai si [done] sur [total] avance ; faux s'il redit la dernière progression. */
    fun admit(done: Int, total: Int): Boolean {
        check(total >= 0 && done in 0..total) { "progression $done sur $total" }
        check(this.total == UNSET || total == this.total) { "total changé : ${this.total} puis $total" }
        check(done >= this.done) { "progression en recul : ${this.done} puis $done" }
        if (done == this.done) return false
        this.total = total
        this.done = done
        return true
    }

    private companion object {
        const val UNSET = -1
    }
}
