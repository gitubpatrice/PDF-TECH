package com.pdftech.pdf_tech.engine.measure

import android.os.Bundle
import com.pdftech.pdf_tech.engine.document.PdfMemory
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

/** Ce qu'une mesure fait tourner : la tâche de l'outil, ou l'analyse d'une session (D-062, C.3.1 ; [AnalysisStep]). */
internal enum class MeasuredWork { TOOL, ANALYSIS }

/**
 * Ce qui change d'une mesure à l'autre d'un même cas : l'annulation à [cancel] (E3), un lest de [ballastMiB] Mio
 * (E3.3), l'entrée livrée par [delivery], la dernière étape, [lastStage] (E3.4), le travail mesuré, [work], et la mémoire
 * principale de PdfBox, [mainMemoryMiB] Mio (D-062, C.3.1). Par défaut, une mesure ordinaire de l'outil.
 */
internal data class MeasureConditions(
    val cancel: CancelPoint? = null,
    val ballastMiB: Int = 0,
    val delivery: Delivery = Delivery.DIRECT,
    val lastStage: Stage = Stage.RUN,
    val work: MeasuredWork = MeasuredWork.TOOL,
    val mainMemoryMiB: Int = PRODUCTION_MAIN_MEMORY_MIB,
) {
    companion object {
        /** La mémoire principale d'un outil en production ([PdfMemory.MAIN_MEMORY_BYTES]). */
        const val PRODUCTION_MAIN_MEMORY_MIB = (PdfMemory.MAIN_MEMORY_BYTES shr 20).toInt()
    }
}

/**
 * Une mesure : le cas [case] de l'oracle, sur le fichier [input], `check` puis `run`, dans les [conditions] voulues ; sa
 * fiche s'écrit dans [fiche]. Elle traverse vers le processus des mesures dans un [Bundle].
 */
internal class MeasureRequest(
    val case: OracleCase,
    val input: File,
    val fiche: File,
    val conditions: MeasureConditions = MeasureConditions(),
) {
    fun toBundle() = Bundle().apply {
        putString(CASE, case.json.toString())
        putString(INPUT, input.path)
        putString(FICHE, fiche.path)
        putInt(BALLAST, conditions.ballastMiB)
        putString(DELIVERY, conditions.delivery.name)
        putString(LAST_STAGE, conditions.lastStage.name)
        putString(WORK, conditions.work.name)
        putInt(MAIN_MEMORY, conditions.mainMemoryMiB)
        conditions.cancel?.let {
            putString(CANCEL_STAGE, it.stage.name)
            putString(CANCEL_PHASE, it.phase.name)
        }
    }

    companion object {
        private const val CASE = "case"
        private const val INPUT = "input"
        private const val FICHE = "fiche"
        private const val BALLAST = "ballastMiB"
        private const val DELIVERY = "delivery"
        private const val LAST_STAGE = "lastStage"
        private const val WORK = "work"
        private const val MAIN_MEMORY = "mainMemoryMiB"
        private const val CANCEL_STAGE = "cancelStage"
        private const val CANCEL_PHASE = "cancelPhase"

        fun of(bundle: Bundle) = MeasureRequest(
            OracleCase(JSONObject(checkNotNull(bundle.getString(CASE)))),
            File(checkNotNull(bundle.getString(INPUT))),
            File(checkNotNull(bundle.getString(FICHE))),
            MeasureConditions(
                bundle.getString(CANCEL_STAGE)?.let { stage ->
                    CancelPoint(Stage.valueOf(stage), Phase.valueOf(checkNotNull(bundle.getString(CANCEL_PHASE))))
                },
                bundle.getInt(BALLAST),
                Delivery.valueOf(checkNotNull(bundle.getString(DELIVERY))),
                Stage.valueOf(checkNotNull(bundle.getString(LAST_STAGE))),
                MeasuredWork.valueOf(checkNotNull(bundle.getString(WORK))),
                bundle.getInt(MAIN_MEMORY),
            ),
        )
    }
}
