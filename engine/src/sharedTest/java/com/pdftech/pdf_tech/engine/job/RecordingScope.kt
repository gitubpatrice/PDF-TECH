package com.pdftech.pdf_tech.engine.job

/**
 * Ce que reçoit un outil pendant sa modification, pour les tests JVM et instrumentés (`src/sharedTest`) : il note les
 * points d'annulation et la progression, et annule au point numéro [cancelledAt] (jamais par défaut), par
 * [JobCancelledException], comme la tâche.
 */
internal class RecordingScope(private val cancelledAt: Int = Int.MAX_VALUE) : ModifyScope {
    var checkpoints = 0
        private set

    /** Chaque progression reçue, `fait` et `total`. */
    val progress = mutableListOf<Pair<Int, Int>>()

    override fun checkpoint() {
        if (++checkpoints >= cancelledAt) throw JobCancelledException()
    }

    override fun progress(done: Int, total: Int) {
        progress += done to total
    }
}
