package com.pdftech.pdf_tech.engine.job

/**
 * Les deux étapes d'une tâche sur un document (D-061, E1) : leurs phases, dans leur ordre, et où chacune commence dans
 * leur progression ([StepProgress]).
 */
internal enum class Stage(val phases: List<Phase>, private val progress: StepProgress) {
    CHECK(listOf(Phase.COPY, Phase.OPEN, Phase.MEASURE), StepProgress.ofCheck { _, _ -> }),
    RUN(Phase.entries, StepProgress.ofRun { _, _ -> }),
    ;

    fun startOf(phase: Phase): Int = progress.startOf(phase)

    /**
     * La phase dont une progression [done] rapporte le travail, parmi celles que la tâche [traverses] : celle qui la
     * contient, sa fin comprise, son début exclu. Une phase sautée (les empreintes d'une réécriture, la recopie d'une
     * copie gardée) se donne entière à la progression qui la passe, qui rapporte le travail de la phase traversée
     * suivante.
     */
    fun phaseOf(done: Int, traverses: List<Phase>): Phase = traverses.first { done <= endOf(it) }

    private fun endOf(phase: Phase): Int = phases.getOrNull(phases.indexOf(phase) + 1)?.let(::startOf) ?: StepProgress.TOTAL
}
