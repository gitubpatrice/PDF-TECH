package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.client.Frontier
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.job.StepProgress
import kotlinx.coroutines.TimeoutCancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import java.io.File

/**
 * Des cas de l'oracle de Pivoter joués par le vrai service, dans `:pdf`, à la grâce de production, et jugés de même :
 * la matrice des corpus ([PivoterMatrixTest], D-061, E1) et les paires de plafonds de production
 * ([ProductionCeilingsTest], E3.3). Chaque cas fait son plan, puis son exécution, conséquences acceptées.
 *
 * Ce qui se juge ici, sans PdfBox : l'issue et ses termes, le mode (un ajout commence par l'entrée, octet pour octet,
 * lu en flux), la progression, ce que la tâche laisse dans les dossiers de l'appli.
 */
internal abstract class OracleCaseHarness : FrontierHarness(EngineService::class.java) {
    private val production = engineJobs(Frontier.GRACE_MILLIS)

    @After
    fun closeProduction() = production.close()

    /** [case] joué de bout en bout et jugé : sa fiche, et l'espace de travail où il a tourné. */
    protected fun played(case: OracleCase): Pair<CaseFiche, WorkspaceRef> {
        val fiche = CaseFiche(case)
        val input = Corpus.file(case.input)
        val workspace = newWorkspace()
        val before = AppFiles.beside(context, directoryOf(workspace))
        val timeout = timeoutFor(input)
        fiche.freeBytes = context.noBackupFilesDir.usableSpace
        try {
            val played = played(case.request(workspace), opener(input), production, timeout)
            fiche.terms = played.terms
            fiche.checkMillis = played.checkMillis
            fiche.runMillis = played.runMillis
            fiche.outcome = played.outcome
            judge(fiche, input, workspace, played.events)
        } catch (late: TimeoutCancellationException) {
            fiche.problems += "délai de $timeout ms dépassé (${late.message})"
            stopEngine()
        }
        fiche.problems += AppFiles.beside(context, directoryOf(workspace)).changedSince(before)
            .map { "hors de son espace : $it" }
        return fiche to workspace
    }

    private fun judge(fiche: CaseFiche, input: File, workspace: WorkspaceRef, events: List<JobEvent<Outputs>>) {
        val outcome = checkNotNull(fiche.outcome)
        if (outcome.dependsOnTheDevice()) {
            fiche.unplayed = "$outcome, ${fiche.freeBytes} octets libres"
            return
        }
        val output = outputFileIn(workspace).takeIf(File::exists)
        fiche.mode = output?.let { PivoterOracle.modeOf(it, input) }
        if (!fiche.case.admits(outcome, fiche.terms, fiche.mode)) {
            fiche.problems += "issue $outcome (termes ${fiche.terms}, mode ${fiche.mode}) ; " +
                "attendue : ${fiche.case.expected}"
        }
        val left = AppFiles.inside(directoryOf(workspace)) - LEFT_BY_A_TASK
        if (left.isNotEmpty()) fiche.problems += "laissé dans l'espace de travail : $left"
        if (outcome !is Outcome.Done) {
            if (output != null) fiche.problems += "une sortie sans Done"
            return
        }
        if (output == null) fiche.problems += "Done sans sortie"
        if (events.dropLast(1).lastOrNull() != JobEvent.Progress(StepProgress.TOTAL, StepProgress.TOTAL)) {
            fiche.problems += "progression non totale : ${events.dropLast(1).lastOrNull()}"
        }
    }

    /** Aucun problème, et chaque cas joué : un cas que le manque de place a empêché n'est jamais vert. */
    protected fun assertEachCaseHeld(fiches: List<CaseFiche>) {
        val unplayed = fiches.mapNotNull { fiche -> fiche.unplayed?.let { "${fiche.case.id} : $it" } }
        val problems = fiches.flatMap { fiche -> fiche.problems.map { "${fiche.case.id} : $it" } }
        assertWithMessage("problèmes :\n${problems.joinToString("\n")}").that(problems).isEmpty()
        assertWithMessage("non joués :\n${unplayed.joinToString("\n")}").that(unplayed).isEmpty()
    }

    private companion object {
        /** Le manque de place ne dit rien du document : le cas n'est pas joué, jamais vert. */
        fun Outcome<Outputs>.dependsOnTheDevice(): Boolean =
            (this is Outcome.Refused && reasons.any { it is Refusal.NotEnoughSpace }) ||
                (this is Outcome.Failed && failure == Failure.StorageFull)
    }
}

/** Ce qu'un cas a donné, ce qu'on en a vu, et ce qui ne va pas : exportée pour la relecture sur PC. */
internal class CaseFiche(val case: OracleCase) {
    var outcome: Outcome<Outputs>? = null
    var terms: PlanTerms? = null
    var mode: String? = null
    var renderedPages: Int? = null
    var checkMillis = 0L
    var runMillis = 0L
    var freeBytes = 0L
    var unplayed: String? = null
    val problems = mutableListOf<String>()
    val notes = mutableListOf<String>()

    fun json(): JSONObject = JSONObject()
        .put("id", case.id)
        .put("input", case.input)
        .put("rotation", case.rotation.name)
        .put("outcome", outcome.toString())
        .put("consequences", JSONArray(terms?.consequences?.map { it.toString() }.orEmpty()))
        .put("notices", JSONArray(terms?.notices?.map { it.toString() }.orEmpty()))
        .put("mode", mode ?: JSONObject.NULL)
        .put("rendered_pages", renderedPages ?: JSONObject.NULL)
        .put("check_ms", checkMillis)
        .put("run_ms", runMillis)
        .put("unplayed", unplayed ?: JSONObject.NULL)
        .put("problems", JSONArray(problems))
        .put("notes", JSONArray(notes))
}
