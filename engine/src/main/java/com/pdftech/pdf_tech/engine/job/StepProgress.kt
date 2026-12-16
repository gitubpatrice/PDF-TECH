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
 * Les parts suivent la durée de chaque phase sur le Galaxy S9, au corpus de mesure, en centièmes de l'étape : la mesure
 * n'en dit pas plus (D-061, E3.5 ; `tools/mesures_pivoter.py`). `run` a deux modes et une seule liste, faite avant que
 * la garde choisisse : chaque part y est la moyenne des deux, et une réécriture complète, qui saute les empreintes, fait
 * avancer la barre de leurs huit centièmes d'un coup. La relecture et la recopie, dont une seule travaille, ont chacune
 * le plus petit centième, comme la modification de Pivoter, qui ne pèse rien. Un outil dont la modification pèse aura
 * ses parts, mesurées de même.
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
        fun ofCheck(report: (Int, Int) -> Unit) = StepProgress(CHECK_PARTS, report)

        /** `run` : toutes ses phases. */
        fun ofRun(report: (Int, Int) -> Unit) = StepProgress(RUN_PARTS, report)

        /** Sur le S9, `check` : la copie 1,4 %, l'ouverture 92 %, les mesures 6,5 %. */
        private val CHECK_PARTS = listOf(Phase.COPY to 1, Phase.OPEN to 92, Phase.MEASURE to 7)

        /**
         * Sur le S9, `run` complet puis incrémental : la relecture 0,7 et 0,2 %, l'ouverture 71 et 57 %, les mesures
         * 4,3 et 3,4 %, chaque empreinte 0 et 16 %, la modification 0,1 et 0 %, l'écriture 24 et 7 %.
         */
        private val RUN_PARTS = listOf(
            Phase.REREAD to 1,
            Phase.COPY to 1,
            Phase.OPEN to 62,
            Phase.MEASURE to 4,
            Phase.BEFORE to 8,
            Phase.MODIFY to 1,
            Phase.AFTER to 8,
            Phase.WRITE to 15,
        )
    }
}
