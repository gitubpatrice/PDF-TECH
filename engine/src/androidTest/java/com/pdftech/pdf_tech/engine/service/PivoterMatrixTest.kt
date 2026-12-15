package com.pdftech.pdf_tech.engine.service

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.client.Frontier
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.job.StepProgress
import kotlinx.coroutines.TimeoutCancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * La matrice corpus × Pivoter (D-061, E1 ; R-09, R-11, R-12, R-17) : chaque cas de `corpus/pivoter.json`, écrit hors
 * du moteur par `tools/make_oracle_pivoter.py`, fait par le vrai service dans `:pdf`, à la grâce de production. Chaque
 * cas fait son plan, puis son exécution, conséquences acceptées, et doit finir sur l'issue que l'oracle attend.
 *
 * Ce qui se voit ici, sans PdfBox : l'issue et ses termes, le mode (un ajout commence par l'entrée, octet pour octet),
 * la progression, ce que la tâche laisse dans les dossiers de l'appli, et la sortie relue par PdfRenderer (le nombre
 * de pages, leurs dimensions tournées). La rotation exacte, le chiffrement et le reste se jugent sur PC (E2,
 * `tools/check_pivoter.py`), sur l'entrée, la sortie et la fiche de chaque cas, exportées dans le stockage externe.
 */
internal class PivoterMatrixTest : FrontierHarness(EngineService::class.java) {
    private val production = engineJobs(Frontier.GRACE_MILLIS)

    @After
    fun closeProduction() = production.close()

    @Test
    fun everyCaseOfTheVersionedCorpusEndsAsAnOutcomeTheOracleAdmits() = everyCaseEndsAsAnOutcomeTheOracleAdmits(
        CorpusPart.VERSIONED,
    )

    @Test
    fun everyCaseOfTheRealCorpusEndsAsAnOutcomeTheOracleAdmits() = everyCaseEndsAsAnOutcomeTheOracleAdmits(
        CorpusPart.REAL,
    )

    private fun everyCaseEndsAsAnOutcomeTheOracleAdmits(part: CorpusPart) {
        part.assumeOnTheDevice()
        val cases = PivoterOracle.cases(part)
        assertCovers(cases, part)
        val export = ProofExport.run(context, part.export(EXPORT))
        val fiches = cases.map { played(it, File(export, it.id)) }
        ProofExport.write(File(export, FICHES), fiches.map(Fiche::json))

        val unplayed = fiches.mapNotNull { fiche -> fiche.unplayed?.let { "${fiche.case.id} : $it" } }
        val problems = fiches.flatMap { fiche -> fiche.problems.map { "${fiche.case.id} : $it" } }
        assertWithMessage("problèmes :\n${problems.joinToString("\n")}").that(problems).isEmpty()
        assertWithMessage("non joués :\n${unplayed.joinToString("\n")}").that(unplayed).isEmpty()
    }

    /** Le cas joué de bout en bout, jugé, et exporté dans [export] ; ses problèmes vont dans sa fiche. */
    private fun played(case: OracleCase, export: File): Fiche {
        val fiche = Fiche(case)
        val input = Corpus.file(case.input)
        val bytes = input.readBytes()
        val workspace = newWorkspace()
        val before = AppFiles.beside(context, directoryOf(workspace))
        val inputs = opener(input)
        val timeout = timeoutFor(input)
        fiche.freeBytes = context.noBackupFilesDir.usableSpace
        try {
            val played = played(case.request(workspace), inputs, production, timeout)
            fiche.terms = played.terms
            fiche.checkMillis = played.checkMillis
            fiche.runMillis = played.runMillis
            fiche.outcome = played.outcome
            judge(fiche, bytes, workspace, played.events)
        } catch (late: TimeoutCancellationException) {
            fiche.problems += "délai de $timeout ms dépassé (${late.message})"
            stopEngine()
        }
        fiche.problems += AppFiles.beside(context, directoryOf(workspace)).changedSince(before)
            .map { "hors de son espace : $it" }
        export.mkdirs()
        input.copyTo(File(export, EXPORTED_INPUT), overwrite = true)
        outputFileIn(workspace).takeIf(File::exists)?.copyTo(File(export, EXPORTED_OUTPUT), overwrite = true)
        return fiche
    }

    private fun judge(fiche: Fiche, input: ByteArray, workspace: WorkspaceRef, events: List<JobEvent<Outputs>>) {
        val outcome = checkNotNull(fiche.outcome)
        if (outcome.dependsOnTheDevice()) {
            fiche.unplayed = "$outcome, ${fiche.freeBytes} octets libres"
            return
        }
        val output = outputFileIn(workspace).takeIf(File::exists)
        fiche.mode = output?.let { PivoterOracle.modeOf(it.readBytes(), input) }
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
        output?.let { rendered(fiche, Corpus.file(fiche.case.input), it) }
    }

    /**
     * La sortie relue par PdfRenderer : autant de pages que l'oracle en dit, chacune aux dimensions de l'entrée,
     * échangées par un quart ou trois quarts de tour quand elle n'est pas carrée. Seuls s'essaient les fichiers que
     * l'oracle dit lisibles par PdfRenderer (`pdfium`) : il ne reçoit pas de mot de passe avant l'API 35, et sous
     * l'API 26 un document qu'il refuse l'empêche d'en ouvrir aucun autre dans le processus. Un refus est donc un
     * problème, et la fiche dit ce qui ne s'est pas essayé ; la relecture sur PC en juge.
     */
    private fun rendered(fiche: Fiche, input: File, output: File) {
        if (!fiche.case.pdfiumOpensOutput) {
            fiche.notes += "sortie chiffrée d'un mot de passe utilisateur : PdfRenderer ne l'ouvre pas"
            return
        }
        when (val after = pagesOf(output)) {
            is Rendering.Refused -> fiche.problems += "PdfRenderer n'ouvre pas la sortie : ${after.reason}"
            is Rendering.Pages -> {
                fiche.renderedPages = after.sizes.size
                if (fiche.case.pages != null && after.sizes.size != fiche.case.pages) {
                    fiche.problems += "${after.sizes.size} pages rendues, ${fiche.case.pages} attendues"
                }
                if (fiche.case.pdfiumOpensInput) {
                    turned(fiche, pagesOf(input), after.sizes)
                } else {
                    fiche.notes += "entrée que PdfRenderer n'ouvre pas : dimensions non comparées"
                }
            }
        }
    }

    /** Chaque page de [after] a les dimensions de celle de [before], tournées comme la demande le dit. */
    private fun turned(fiche: Fiche, before: Rendering, after: List<Pair<Int, Int>>) {
        val quarter = fiche.case.rotation != Rotation.HALF
        when (before) {
            is Rendering.Refused -> fiche.problems += "PdfRenderer n'ouvre pas l'entrée : ${before.reason}"
            is Rendering.Pages -> if (before.sizes.size != after.size) {
                fiche.problems += "${before.sizes.size} pages dans l'entrée, ${after.size} dans la sortie"
            } else {
                before.sizes.zip(after).forEachIndexed { index, (page, rotated) ->
                    val (width, height) = page
                    val expected = if (quarter && width != height) height to width else page
                    if (rotated != expected) fiche.problems += "page ${index + 1} : $rotated, attendu $expected"
                }
            }
        }
    }

    /** Largeur et hauteur de chaque page de [file], en points, ou ce que dit PdfRenderer en le refusant. */
    private fun pagesOf(file: File): Rendering {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return try {
            PdfRenderer(descriptor).use { pages ->
                Rendering.Pages(
                    (0 until pages.pageCount).map { index -> pages.openPage(index).use { it.width to it.height } },
                )
            }
        } catch (refused: IOException) {
            descriptor.close()
            Rendering.Refused("$refused")
        } catch (refused: SecurityException) {
            descriptor.close()
            Rendering.Refused("$refused")
        }
    }

    /** Ce que PdfRenderer lit d'un fichier : ses pages, ou son refus. */
    private sealed interface Rendering {
        class Pages(val sizes: List<Pair<Int, Int>>) : Rendering

        class Refused(val reason: String) : Rendering
    }

    /**
     * L'oracle joue chaque fichier de [part] ; sur le corpus versionné, il couvre en plus chaque genre d'issue, et des
     * sorties que PdfRenderer relit avec leur entrée : régénéré plus pauvre, il ferait passer ce test à vide. Le corpus
     * réel n'a pas à tout couvrir : ses fichiers sont choisis pour leurs producteurs, pas pour leurs issues.
     */
    private fun assertCovers(cases: List<OracleCase>, part: CorpusPart) {
        val files = if (part == CorpusPart.REAL) Corpus.realFacts else Corpus.facts
        assertThat(cases.map { it.input }.toSet()).containsExactlyElementsIn(files.keys)
        if (part == CorpusPart.REAL) return
        assertThat(cases.map { it.expected.getString("mode") }.toSet())
            .containsExactly("refused", PivoterOracle.FULL, PivoterOracle.INCREMENTAL)
        assertThat(cases.filter { it.pdfiumOpensInput && it.pdfiumOpensOutput }.map { it.rotation }.toSet())
            .containsExactlyElementsIn(Rotation.entries)
        assertThat(cases.map { it.rotation }.toSet()).containsExactlyElementsIn(Rotation.entries)
    }

    /** Ce qu'un cas a donné, ce qu'on en a vu, et ce qui ne va pas : exportée pour la relecture sur PC. */
    class Fiche(val case: OracleCase) {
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

    private companion object {
        const val EXPORT = "matrice"
        const val FICHES = "fiches.json"
        const val EXPORTED_INPUT = "entree.pdf"
        const val EXPORTED_OUTPUT = "sortie.pdf"

        /** Le manque de place ne dit rien du document : le cas n'est pas joué, jamais vert. */
        fun Outcome<Outputs>.dependsOnTheDevice(): Boolean =
            (this is Outcome.Refused && reasons.any { it is Refusal.NotEnoughSpace }) ||
                (this is Outcome.Failed && failure == Failure.StorageFull)
    }
}
