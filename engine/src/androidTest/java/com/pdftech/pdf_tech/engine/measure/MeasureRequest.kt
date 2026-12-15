package com.pdftech.pdf_tech.engine.measure

import android.os.Bundle
import com.pdftech.pdf_tech.engine.job.Phase
import com.pdftech.pdf_tech.engine.job.StepProgress
import com.pdftech.pdf_tech.engine.service.OracleCase
import org.json.JSONObject
import java.io.File

/** Les deux étapes d'une tâche sur un document, telles que la mesure les fait tourner l'une après l'autre. */
internal enum class Stage {
    CHECK,
    RUN,
    ;

    /** La progression de production de l'étape, qui ne rapporte rien : on n'en lit que les débuts de ses phases. */
    fun progress(): StepProgress = when (this) {
        CHECK -> StepProgress.ofCheck { _, _ -> }
        RUN -> StepProgress.ofRun { _, _ -> }
    }

    /**
     * Les phases de l'étape et le début de chacune, dans leur ordre, lus dans [StepProgress] lui-même : sa répartition
     * n'est écrite qu'une fois. `startOf` refuse une phase hors de l'étape, ce qui la laisse hors de la liste.
     */
    fun starts(): List<Pair<Phase, Int>> {
        val progress = progress()
        return Phase.entries.mapNotNull { phase -> runCatching { phase to progress.startOf(phase) }.getOrNull() }
    }
}

/** Annuler [stage] quand sa progression entre dans [phase] (D-061, E3, précisions de conception, point 3). */
internal data class CancelPoint(val stage: Stage, val phase: Phase) {
    /** La progression à laquelle la phase commence : 0 annule avant le premier point. */
    val value: Int get() = stage.progress().startOf(phase)
}

/**
 * Une mesure : le cas [case] de l'oracle, sur le fichier [input], `check` puis `run`, éventuellement annulée à
 * [cancel], sous un lest de [ballastMiB] Mio (E3.3) ; sa fiche s'écrit dans [fiche]. Elle traverse vers le processus des
 * mesures dans un [Bundle].
 */
internal class MeasureRequest(
    val case: OracleCase,
    val input: File,
    val cancel: CancelPoint?,
    val fiche: File,
    val ballastMiB: Int = 0,
) {
    fun toBundle() = Bundle().apply {
        putString(CASE, case.json.toString())
        putString(INPUT, input.path)
        putString(FICHE, fiche.path)
        putInt(BALLAST, ballastMiB)
        cancel?.let {
            putString(CANCEL_STAGE, it.stage.name)
            putString(CANCEL_PHASE, it.phase.name)
        }
    }

    companion object {
        private const val CASE = "case"
        private const val INPUT = "input"
        private const val FICHE = "fiche"
        private const val BALLAST = "ballastMiB"
        private const val CANCEL_STAGE = "cancelStage"
        private const val CANCEL_PHASE = "cancelPhase"

        fun of(bundle: Bundle) = MeasureRequest(
            OracleCase(JSONObject(checkNotNull(bundle.getString(CASE)))),
            File(checkNotNull(bundle.getString(INPUT))),
            bundle.getString(CANCEL_STAGE)?.let { stage ->
                CancelPoint(Stage.valueOf(stage), Phase.valueOf(checkNotNull(bundle.getString(CANCEL_PHASE))))
            },
            File(checkNotNull(bundle.getString(FICHE))),
            bundle.getInt(BALLAST),
        )
    }
}
