package com.pdftech.pdf_tech.engine.write

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.Guard
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.Opening
import com.pdftech.pdf_tech.engine.document.OracleVerdicts
import com.pdftech.pdf_tech.engine.document.PdfMemory
import com.pdftech.pdf_tech.engine.document.SaveMode
import com.pdftech.pdf_tech.engine.document.TestLimits
import com.pdftech.pdf_tech.engine.document.Verdict
import com.pdftech.pdf_tech.engine.job.RecordingScope
import com.pdftech.pdf_tech.engine.service.CorpusPart
import com.pdftech.pdf_tech.engine.service.OracleCase
import com.pdftech.pdf_tech.engine.service.PivoterOracle
import com.pdftech.pdf_tech.engine.service.ProofExport
import com.pdftech.pdf_tech.engine.service.Tools
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * La révision et sa prévision sur tout le corpus (D-061, E1, point 7 ; R-20, D-060 décision 7). Chaque cas que
 * l'oracle de Pivoter dit fait (`corpus/pivoter.json`) est ouvert avec son mot de passe, jugé par la garde, puis mesuré
 * et enregistré comme le fait la tâche ([SavePlan.measure], puis [SavePlan.save]). Dans le processus du test, car la
 * borne ne sort pas du service ; sous Android, car sous la JVM le journal de PdfBox lève sur des fichiers du corpus.
 *
 * - La garde choisit le mode et les termes de l'oracle : chaque mode est joué là où la tâche le jouerait.
 * - Chaque enregistrement et sa borne se tiennent ([SizeBound]) : la sortie entière d'une réécriture complète, la
 *   révision d'un ajout. Que l'écrit ne dépasse pas la borne, [PendingOutput] le tient déjà à l'exécution ; ce test
 *   voit en plus qu'aucune borne n'est démesurée, ce qui refuserait des documents qui tiennent.
 * - Un ajout écrit dans sa fiche les objets que l'outil annonce changer, tirés de son annonce par la règle de
 *   [ChangeTracker], et sa sortie à côté. Dans le moteur, l'annonce ne se comparerait qu'à son propre effet, la même
 *   règle donnant la prévision et les changements : sur PC, E2 tire des octets de l'entrée et de la sortie les objets
 *   vraiment changés, et les confronte à la fiche.
 *
 * Tout va dans `partie-e/revision/`.
 */
class SaveSizeOnTheCorpusTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.noBackupFilesDir, "taille-corpus")

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        folder.deleteRecursively()
    }

    @After
    fun tearDown() {
        folder.deleteRecursively()
    }

    @Test
    fun everySaveOfTheCorpusHoldsItsBoundAndEachAdditionWritesWhatItAnnounces() {
        val cases = PivoterOracle.cases(CorpusPart.VERSIONED).filter { it.expected.getString(MODE) != REFUSED }
        val export = ProofExport.run(context, EXPORT)
        val fiches = cases.map { saved(it, File(export, it.id)) }
        ProofExport.write(File(export, FICHES), fiches.map(Fiche::json))

        val problems = fiches.flatMap { fiche -> fiche.problems.map { "${fiche.case.id} : $it" } }
        assertWithMessage("problèmes :\n${problems.joinToString("\n")}").that(problems).isEmpty()
        // Les deux modes, et chaque ajout annonce des objets : sinon ce test passerait à vide.
        assertThat(fiches.map { it.mode }.toSet()).containsExactly(SaveMode.FULL, SaveMode.INCREMENTAL)
        val additions = fiches.filter { it.mode == SaveMode.INCREMENTAL }
        assertWithMessage("ajouts sans annonce").that(additions.filter { it.announced.isEmpty() }.map { it.case.id })
            .isEmpty()
    }

    /** Le cas ouvert, puis enregistré ; ses problèmes vont dans sa fiche, la sortie d'un ajout dans [export]. */
    private fun saved(case: OracleCase, export: File): Fiche {
        val fiche = Fiche(case)
        val input = Corpus.file(case.input)
        when (val opening = opened(input, case.password)) {
            is Opening.Refused -> fiche.problems += "refusé à l'ouverture : ${opening.reason}"
            is Opening.Opened -> opening.document.use { saved(fiche, it, input, export) }
        }
        return fiche
    }

    /** [document], l'entrée [input] ouverte, jugé par la garde, puis mesuré et enregistré comme le fait la tâche. */
    private fun saved(fiche: Fiche, document: OpenedDocument, input: File, export: File) {
        val case = fiche.case
        val work = Tools.ofThisProcess().route(case.request(WORKSPACE))
        val verdict = work.limits.withPages(Guard.judge(document.facts, work.modification), document.facts.pages)
        if (verdict !is Verdict.Allowed) {
            fiche.problems += "refusé par la garde : $verdict"
            return
        }
        fiche.mode = verdict.mode
        if (verdict.mode.name.lowercase() != case.expected.getString(MODE) ||
            verdict.terms != OracleVerdicts.termsOf(case.expected)
        ) {
            fiche.problems += "garde : ${verdict.mode}, ${verdict.terms} ; attendus : ${case.expected}"
        }
        val revision = work.tool.revision(document.document) {}
        val size = SavePlan.measure(document, verdict.mode, input.length(), revision) {}
        if (verdict.mode == SaveMode.INCREMENTAL) fiche.announced = announced(document, revision)
        val output = ByteArrayOutputStream()
        val edit = Edit(revision) { pdf -> work.tool.modify(pdf, RecordingScope()) }
        SavePlan.save(document, verdict, edit, output, RecordedSaveScope())
        judge(fiche, input, output.toByteArray(), size, export)
    }

    /** L'écrit face à sa borne ; un ajout commence par l'entrée, et sa sortie est exportée. */
    private fun judge(fiche: Fiche, input: File, output: ByteArray, size: SaveSize, export: File) {
        val incremental = fiche.mode == SaveMode.INCREMENTAL
        fiche.counted = if (incremental) size.revisionBytes else size.outputBytes
        fiche.written = if (incremental) output.size - input.length() else output.size.toLong()
        SizeBound.problem(fiche.counted, fiche.written)?.let { fiche.problems += it }
        if (!incremental) return
        if (PivoterOracle.modeOf(output, input.readBytes()) != PivoterOracle.INCREMENTAL) {
            fiche.problems += "un ajout qui ne commence pas par l'entrée"
        }
        export.mkdirs()
        File(export, EXPORTED_OUTPUT).writeBytes(output)
    }

    /**
     * Les objets numérotés que fait écrire ce qu'annonce [revision] dans [document], tel qu'il est avant la modification
     * (`n g`, par numéro) : la prévision que [SavePlan] confronte aux changements.
     */
    private fun announced(document: OpenedDocument, revision: Revision): List<String> {
        val graph = ObjectGraph.of(document.document.document, revision.touched) {}
        return ChangeTracker.predicted(graph).keys.sortedBy { it.number }.map { "${it.number} ${it.generation}" }
    }

    private fun opened(input: File, password: String?): Opening {
        val memory = PdfMemory(File(folder, SCRATCH).apply { mkdirs() }, Long.MAX_VALUE, TestLimits.NO_WORKING_CEILING)
        return DocumentOpener.open(RandomAccessFile(input, "r").channel, password?.let(::Password), memory) {}
    }

    /** Ce qu'un cas a donné, et ce qui ne va pas : exportée pour la relecture sur PC. */
    private class Fiche(val case: OracleCase) {
        var mode: SaveMode? = null
        var counted = 0L
        var written = 0L
        var announced = emptyList<String>()
        val problems = mutableListOf<String>()

        fun json(): JSONObject = JSONObject()
            .put("id", case.id)
            .put("input", case.input)
            .put("mode", mode?.name?.lowercase() ?: JSONObject.NULL)
            .put("counted", counted)
            .put("written", written)
            .put("announced", if (mode == SaveMode.INCREMENTAL) JSONArray(announced) else JSONObject.NULL)
            .put("problems", JSONArray(problems))
    }

    private companion object {
        const val EXPORT = "revision"
        const val FICHES = "fiches.json"
        const val EXPORTED_OUTPUT = "sortie.pdf"
        const val SCRATCH = "scratch"
        const val MODE = "mode"
        const val REFUSED = "refused"

        /** La demande ne sert qu'à choisir l'outil : rien ne s'écrit dans cet espace. */
        val WORKSPACE = WorkspaceRef("taille-corpus")
    }
}
