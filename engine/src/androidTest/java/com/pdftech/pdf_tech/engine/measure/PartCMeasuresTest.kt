package com.pdftech.pdf_tech.engine.measure

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.service.CorpusPart
import com.pdftech.pdf_tech.engine.service.OracleCase
import com.pdftech.pdf_tech.engine.service.PivoterOracle
import com.pdftech.pdf_tech.engine.service.ProofExport
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Les mesures de l'analyse d'une session (D-062, C.3.1), sur demande seulement (`-e mesures 1`), dans l'APK non
 * debuggable (`-Ppdftech.mesures=true`), comme [PartEMeasuresTest]. Leurs fiches s'exportent dans `partie-e/analyse/` et
 * `partie-e/analyse-lest/`, chaque passage avec son résumé (`resume.json`). Le test n'affirme que ce qui doit tenir :
 * chaque document finit analysé, ou manque de mémoire sous un lest ; il ne fixe rien, D-062 décide.
 */
class PartCMeasuresTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun onlyWhenAskedAndNeverDebuggable() {
        Measures.assumeAsked()
        Measures.requireNotDebuggable()
        CorpusPart.REAL.assumeOnTheDevice()
    }

    /** La durée de l'analyse de chaque document réel, trois fois sous chaque mémoire principale : leurs médianes. */
    @Test
    fun eachRealAnalysisTimedUnderEachMainMemory() {
        val run = ProofExport.run(context, TIMES)
        Measures.describeDevice(run)
        val problems = mutableListOf<String>()
        val summary = Measures.selected(documents(PivoterOracle.cases(CorpusPart.REAL))).map { case ->
            val medians = JSONObject()
            for (main in MAIN_MEMORIES_MIB) {
                val fiches = (1..REPEATS).map { analysis(case, run, "principale-$main-$it", mainMemoryMiB = main) }
                problems += fiches.filterNot { it.optBoolean(Fiche.ADMITTED) }.map { "${case.id} ($main Mio) : ${Fiche.outcomes(it)}" }
                medians.put("$main", fiches.map { it.getJSONObject(Fiche.ANALYSIS).getLong(Fiche.NANOS) }.sorted()[REPEATS / 2])
            }
            JSONObject().put("input", case.input).put("median_nanos", medians)
        }
        write(run, JSONObject().put("documents", JSONArray(summary)))

        assertWithMessage("documents non analysés").that(problems).isEmpty()
    }

    /**
     * Le besoin en tas de l'analyse de chaque document des deux corpus, par le lest ([HeapNeed]), sous la mémoire
     * principale de `-e principale <Mio>`, celle des outils sans lui.
     */
    @Test
    fun eachAnalysisHasItsNeedInHeap() {
        MeasureCorpus.requireProductionCeilings()
        MeasureCorpus.assumeOnTheDevice()
        val main = InstrumentationRegistry.getArguments().getString(MAIN_MEMORY_ARGUMENT)?.toInt()
            ?: MeasureConditions.PRODUCTION_MAIN_MEMORY_MIB
        val run = ProofExport.run(context, NEEDS)
        Measures.describeDevice(run)
        val heapMiB = (Runtime.getRuntime().maxMemory() / MIB).toInt()
        val cases = Measures.selected(documents(PivoterOracle.cases(CorpusPart.REAL) + MeasureCorpus.cases))
        val needs = cases.associateWith { case ->
            HeapNeed.search(heapMiB) { ballast ->
                HeapNeed.trialOf(analysis(case, run, "lest-$ballast", mainMemoryMiB = main, ballastMiB = ballast))
            }
        }
        val documents = needs.map { (case, need) -> need.json().put("input", case.input) }
        write(
            run,
            JSONObject().put("heap_mib", heapMiB).put(Fiche.MAIN_MEMORY_MIB, main).put("documents", JSONArray(documents)),
        )

        val disturbed = needs.filterValues { it is HeapNeed.Need.Disturbed }.map { (case, need) -> "${case.id} : $need" }
        assertWithMessage("essais troublés : ni analysés ni à court de mémoire, ou un lest non tenu").that(disturbed).isEmpty()
    }

    /** Un cas par fichier de [cases] que Pivoter mène jusqu'à l'écriture : PdfBox les ouvre tous. */
    private fun documents(cases: List<OracleCase>) = cases.filter(OracleCase::writes).distinctBy(OracleCase::input)

    private fun analysis(case: OracleCase, run: File, name: String, mainMemoryMiB: Int, ballastMiB: Int = 0): JSONObject {
        val conditions = MeasureConditions(ballastMiB = ballastMiB, work = MeasuredWork.ANALYSIS, mainMemoryMiB = mainMemoryMiB)
        return Measures.measure(MeasureRequest(case, Corpus.file(case.input), File(run, "${case.id}--$name.json"), conditions))
    }

    private fun write(run: File, summary: JSONObject) = File(run, SUMMARY).writeText(summary.toString(1))

    private companion object {
        const val TIMES = "analyse"
        const val NEEDS = "analyse-lest"
        const val SUMMARY = "resume.json"
        const val MAIN_MEMORY_ARGUMENT = "principale"
        const val MIB = 1L shl 20
        const val REPEATS = 3
        val MAIN_MEMORIES_MIB = listOf(2, 4, 8)
    }
}
