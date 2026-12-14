package com.pdftech.pdf_tech.engine.service

import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.client.Frontier
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.OracleVerdicts
import com.pdftech.pdf_tech.engine.document.objects
import com.pdftech.pdf_tech.engine.document.stringOrNull
import com.pdftech.pdf_tech.engine.job.InputCopy
import com.pdftech.pdf_tech.engine.job.StepProgress
import com.pdftech.pdf_tech.engine.write.Workspace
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
    private val exportRoot = File(checkNotNull(context.getExternalFilesDir(null)), EXPORT)

    @After
    fun closeProduction() = production.close()

    @Test
    fun everyCaseOfTheCorpusEndsAsAnOutcomeTheOracleAdmits() {
        val cases = oracle().getJSONArray("cases").objects().map(::MatrixCase)
        assertCovers(cases)
        val device = "${Build.MODEL.replace(' ', '_')}-api${Build.VERSION.SDK_INT}"
        val export = File(exportRoot, "$device-${System.currentTimeMillis()}")
        val fiches = cases.map { played(it, File(export, it.id)) }
        File(export, FICHES).writeText(JSONArray(fiches.map(Fiche::json)).toString(1))

        val unplayed = fiches.mapNotNull { fiche -> fiche.unplayed?.let { "${fiche.case.id} : $it" } }
        val problems = fiches.flatMap { fiche -> fiche.problems.map { "${fiche.case.id} : $it" } }
        assertWithMessage("problèmes :\n${problems.joinToString("\n")}").that(problems).isEmpty()
        assertWithMessage("non joués :\n${unplayed.joinToString("\n")}").that(unplayed).isEmpty()
    }

    /** Le cas joué de bout en bout, jugé, et exporté dans [export] ; ses problèmes vont dans sa fiche. */
    private fun played(case: MatrixCase, export: File): Fiche {
        val fiche = Fiche(case)
        val input = Corpus.file(case.input)
        val bytes = input.readBytes()
        val workspace = newWorkspace()
        val excluded = listOf(Corpus.copies, exportRoot, directoryOf(workspace))
        val before = AppFiles.of(context, excluded)
        val inputs = opener(input)
        val timeout = TIMEOUT_MILLIS + bytes.size / MIB * MILLIS_PER_MIB
        fiche.freeBytes = context.noBackupFilesDir.usableSpace
        try {
            val request = RotatePages(InputRef(0), workspace, case.rotation, case.password?.let(::Password))
            val started = SystemClock.elapsedRealtime()
            val plan = plan(request, inputs, production, timeout)
            fiche.checkMillis = SystemClock.elapsedRealtime() - started
            val events = if (plan is Outcome.Done) {
                fiche.terms = plan.value.terms
                events(plan.value.acceptingAll(), inputs, production, timeout)
            } else {
                emptyList()
            }
            fiche.runMillis = SystemClock.elapsedRealtime() - started - fiche.checkMillis
            fiche.outcome = when (plan) {
                is Outcome.Done -> finished(events)
                is Outcome.Refused -> plan
                is Outcome.Failed -> plan
            }
            judge(fiche, bytes, workspace, events)
        } catch (late: TimeoutCancellationException) {
            fiche.problems += "délai de $timeout ms dépassé (${late.message})"
            stopEngine()
        }
        fiche.problems += AppFiles.of(context, excluded).changedSince(before).map { "hors de son espace : $it" }
        export.mkdirs()
        input.copyTo(File(export, INPUT), overwrite = true)
        outputFile(workspace).takeIf(File::exists)?.copyTo(File(export, OUTPUT), overwrite = true)
        return fiche
    }

    private fun judge(fiche: Fiche, input: ByteArray, workspace: WorkspaceRef, events: List<JobEvent<Outputs>>) {
        val outcome = checkNotNull(fiche.outcome)
        if (outcome.dependsOnTheDevice()) {
            fiche.unplayed = "$outcome, ${fiche.freeBytes} octets libres"
            return
        }
        val output = outputFile(workspace).takeIf(File::exists)
        fiche.mode = output?.let { if (it.readBytes().startsWith(input)) INCREMENTAL else FULL }
        if (!admits(fiche.case.expected, outcome, fiche.terms, fiche.mode)) {
            fiche.problems += "issue $outcome (termes ${fiche.terms}, mode ${fiche.mode}) ; " +
                "attendue : ${fiche.case.expected}"
        }
        val left = AppFiles.inside(directoryOf(workspace)) - ALLOWED_IN_WORKSPACE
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

    /** Arrête `:pdf`, qui a dépassé son délai, et attend sa mort : il ne travaille pas pendant le cas suivant. */
    private fun stopEngine() {
        pidOf(PDF)?.let(Process::killProcess)
        check(waitUntil(Frontier.GRACE_MILLIS) { pidOf(PDF) == null }) { ":pdf survit à son arrêt" }
    }

    private fun outputFile(workspace: WorkspaceRef) = File(directoryOf(workspace), "${Workspace.OUT}/$OUTPUT_NAME")

    private fun oracle() = JSONObject(
        InstrumentationRegistry.getInstrumentation().context.assets.open(ORACLE).use { String(it.readBytes()) },
    )

    /**
     * L'oracle couvre chaque genre d'issue, et des sorties que PdfRenderer relit avec leur entrée : régénéré plus
     * pauvre, il ferait passer ce test à vide.
     */
    private fun assertCovers(cases: List<MatrixCase>) {
        assertThat(cases.map { it.expected.getString("mode") }.toSet()).containsExactly("refused", FULL, INCREMENTAL)
        assertThat(cases.filter { it.pdfiumOpensInput && it.pdfiumOpensOutput }.map { it.rotation }.toSet())
            .containsExactlyElementsIn(Rotation.entries)
        assertThat(cases.map { it.rotation }.toSet()).containsExactlyElementsIn(Rotation.entries)
        assertThat(cases.map { it.input }.toSet()).hasSize(Corpus.facts.size)
    }

    /**
     * Un cas de l'oracle : un fichier, un mot de passe (ou aucun), une rotation, l'issue attendue, et ce que PdfRenderer
     * ouvre sans mot de passe, de l'entrée et de la sortie attendue.
     */
    class MatrixCase(json: JSONObject) {
        val id: String = json.getString("id")
        val input: String = json.getString("input")
        val password: String? = json.stringOrNull("password")
        val rotation: Rotation = Rotation.valueOf(json.getString("rotation"))
        val pages: Int? = if (json.isNull("pages")) null else json.getInt("pages")
        val expected: JSONObject = json.getJSONObject("expected")
        val pdfiumOpensInput: Boolean = json.getJSONObject("pdfium").getBoolean("input")
        val pdfiumOpensOutput: Boolean = json.getJSONObject("pdfium").getBoolean("output")
    }

    /** Ce qu'un cas a donné, ce qu'on en a vu, et ce qui ne va pas : exportée pour la relecture sur PC. */
    class Fiche(val case: MatrixCase) {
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
        const val ORACLE = "pivoter.json"
        const val EXPORT = "partie-e/matrice"
        const val FICHES = "fiches.json"
        const val INPUT = "entree.pdf"
        const val OUTPUT = "sortie.pdf"
        const val OUTPUT_NAME = FrontierHarness.OUTPUT
        const val PDF = ":pdf"
        const val FULL = "full"
        const val INCREMENTAL = "incremental"
        const val MIB = 1024 * 1024
        const val MILLIS_PER_MIB = 1_000L

        /** Ce que l'espace d'une tâche peut garder : la copie de l'entrée, `scratch/` vide, la sortie. */
        val ALLOWED_IN_WORKSPACE = setOf(
            Workspace.INPUT,
            "${Workspace.INPUT}/${InputCopy.NAME}",
            Workspace.SCRATCH,
            Workspace.OUT,
            "${Workspace.OUT}/$OUTPUT_NAME",
        )

        /** L'issue attendue ([expected]) est celle-ci : mêmes refus dans leur ordre, ou mêmes termes et même mode. */
        fun admits(expected: JSONObject, outcome: Outcome<Outputs>, terms: PlanTerms?, mode: String?): Boolean =
            when (expected.getString("mode")) {
                "refused" -> outcome is Outcome.Refused && outcome.reasons == OracleVerdicts.refusalsOf(expected)
                else -> outcome is Outcome.Done && terms == OracleVerdicts.termsOf(expected) &&
                    mode == expected.getString("mode")
            }

        /** Le manque de place ne dit rien du document : le cas n'est pas joué, jamais vert. */
        fun Outcome<Outputs>.dependsOnTheDevice(): Boolean =
            (this is Outcome.Refused && reasons.any { it is Refusal.NotEnoughSpace }) ||
                (this is Outcome.Failed && failure == Failure.StorageFull)
    }
}
