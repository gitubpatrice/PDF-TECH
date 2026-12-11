package com.pdftech.pdf_tech.engine.job

import java.util.EnumMap

/** Ce qu'une phase a fait d'un travail qu'elle compte : [done] sur [total] (D-060, décision 8). */
internal fun interface Meter {
    fun advance(done: Long, total: Long)
}

/** Les phases d'une étape sur un document, dans leur ordre (D-060, décision 8). */
internal enum class Phase {
    /** À `run`, la relecture de la copie gardée depuis `check`, pour son empreinte : les octets lus. */
    REREAD,

    /** La copie de l'entrée : les octets lus d'un fichier ordinaire ; un tube se donne à sa fin. */
    COPY,

    /** Les plafonds d'avant PdfBox et l'ouverture, donnés à leur fin. */
    OPEN,

    /** La garde, les pages, ce que l'outil annonce et la borne de l'enregistrement, donnés à leur fin. */
    MEASURE,

    /** En incrémental, l'empreinte des objets avant la modification, donnée à sa fin. */
    BEFORE,

    /** La modification : l'unité de l'outil, rapportée à sa part. */
    MODIFY,

    /** En incrémental, l'empreinte après la modification et sa comparaison, données à leur fin. */
    AFTER,

    /** L'écriture : les octets d'un ajout, les objets d'une réécriture, sur ce que la borne a compté. */
    WRITE,
}

/**
 * La progression d'une étape sur un document (R-09, D-060 décision 8) : un total fixe de [TOTAL], réparti entre ses
 * phases par des parts. Chaque phase couvre un intervalle du total ; l'avancer rapporte son début, plus sa part au
 * prorata de ce qu'elle a fait, bornée à sa fin. Atteindre une phase donne leur part entière à celles d'avant : une
 * phase sautée (les empreintes d'un enregistrement complet, la recopie d'une copie gardée) se donne ainsi. Rien ne
 * recule : seule une valeur plus grande part à [report].
 *
 * Les parts sont égales ; la relecture et la recopie se partagent la leur. La partie E les fixe sur le S9, par la durée
 * de chaque phase sur le corpus de mesure.
 */
internal class StepProgress private constructor(parts: List<Pair<Phase, Int>>, private val report: (Int, Int) -> Unit) {
    private val starts = EnumMap<Phase, Int>(Phase::class.java)
    private val ends = EnumMap<Phase, Int>(Phase::class.java)
    private var reported = 0

    init {
        require(parts.zipWithNext().all { (before, after) -> before.first < after.first }) { "phases hors d'ordre : $parts" }
        val whole = parts.sumOf { it.second }
        var before = 0
        for ((phase, part) in parts) {
            starts[phase] = TOTAL * before / whole
            before += part
            ends[phase] = TOTAL * before / whole
        }
    }

    /** [phase] a fait [done] sur [total] ; un total nul ou négatif la donne entière. */
    fun advance(phase: Phase, done: Long, total: Long) {
        val start = checkNotNull(starts[phase]) { "phase $phase hors de l'étape" }
        val end = ends.getValue(phase)
        val value = if (total <= 0) end else start + ((end - start) * (done.coerceIn(0, total).toDouble() / total)).toInt()
        if (value > reported) {
            reported = value
            report(value, TOTAL)
        }
    }

    /** [phase] finie : sa part entière, et celles d'avant. */
    fun finish(phase: Phase) = advance(phase, 1, 1)

    /** Ce que fait [phase], compté par celui qui le fait. */
    fun meter(phase: Phase) = Meter { done, total -> advance(phase, done, total) }

    /** L'étape a rendu `Done` : le total (R-09). */
    fun complete() {
        if (reported < TOTAL) {
            reported = TOTAL
            report(TOTAL, TOTAL)
        }
    }

    /** Où commence [phase] : une progression au-delà dit qu'elle a commencé. */
    fun startOf(phase: Phase): Int = checkNotNull(starts[phase]) { "phase $phase hors de l'étape" }

    companion object {
        const val TOTAL = 1_000

        /** `check` s'arrête aux mesures : ses parts vont aux trois premières phases. */
        fun ofCheck(report: (Int, Int) -> Unit) =
            StepProgress(listOf(Phase.COPY to WHOLE, Phase.OPEN to WHOLE, Phase.MEASURE to WHOLE), report)

        /** `run` : toutes ses phases ; la relecture et la recopie se partagent une part, pour ne jamais reculer. */
        fun ofRun(report: (Int, Int) -> Unit) = StepProgress(
            listOf(
                Phase.REREAD to HALF,
                Phase.COPY to HALF,
                Phase.OPEN to WHOLE,
                Phase.MEASURE to WHOLE,
                Phase.BEFORE to WHOLE,
                Phase.MODIFY to WHOLE,
                Phase.AFTER to WHOLE,
                Phase.WRITE to WHOLE,
            ),
            report,
        )

        private const val HALF = 1
        private const val WHOLE = 2
    }
}
