package com.pdftech.pdf_tech.engine.measure

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.service.CorpusPart
import com.pdftech.pdf_tech.engine.service.OracleCase
import com.pdftech.pdf_tech.engine.service.PivoterOracle
import com.pdftech.pdf_tech.engine.service.ProofExport
import org.json.JSONObject
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Les mesures de Pivoter (D-061, E3), sur demande seulement (`-e mesures 1`), dans l'APK non debuggable
 * (`-Ppdftech.mesures=true`). Chaque mesure tourne dans un processus neuf ; sa fiche s'exporte dans `partie-e/mesures/`,
 * `partie-e/mesures-synthetiques/` ou `partie-e/annulations-mesurees/`, avec l'appareil qui l'a prise
 * (`appareil.json`), que `adb pull` rapatrie et que `tools/mesures_pivoter.py` lit. Le test n'affirme que ce qui doit
 * tenir : chaque issue est celle de l'oracle, chaque annulation annule.
 */
class PartEMeasuresTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun onlyWhenAskedAndNeverDebuggable() {
        Measures.assumeAsked()
        Measures.requireNotDebuggable()
    }

    @Test
    fun eachCaseOfBothCorporaThreeTimesEachInAFreshProcess() {
        CorpusPart.entries.forEach(CorpusPart::assumeOnTheDevice)
        measureEachThreeTimes(CorpusPart.entries.flatMap(PivoterOracle::cases), MEASURES)
    }

    /**
     * Le corpus de mesure (E3.2) : chaque plafond de production, atteint puis dépassé d'un cran. Son export est à part :
     * le script n'en tire ni `k` ni `c`, que fixent les vrais documents.
     */
    @Test
    fun eachCaseOfTheMeasureCorpusThreeTimesEachInAFreshProcess() {
        MeasureCorpus.requireProductionCeilings()
        MeasureCorpus.assumeOnTheDevice()
        measureEachThreeTimes(MeasureCorpus.cases, SYNTHETIC)
    }

    @Test
    fun eachFamilyCancelledAsItEntersEachPhase() {
        CorpusPart.entries.forEach(CorpusPart::assumeOnTheDevice)
        val run = ProofExport.run(context, CANCELLATIONS)
        Measures.describeDevice(run)
        val cancels = Stage.entries.flatMap { stage -> stage.starts().map { (phase, _) -> CancelPoint(stage, phase) } }
        val problems = CorpusPart.entries.flatMap { PivoterOracle.families(it).values }.flatMap { case ->
            cancels.mapNotNull { cancel ->
                val fiche = measure(case, cancel, File(run, "${case.id}--${cancel.stage}-${cancel.phase}.json"))
                val outcome = fiche.optJSONObject(cancel.stage.name)?.optString(Fiche.OUTCOME)
                if (outcome == Fiche.CANCELLED) null else "${case.id} à $cancel : $outcome"
            }
        }
        assertWithMessage("annulations sans effet").that(problems).isEmpty()
    }

    private fun measureEachThreeTimes(cases: List<OracleCase>, suite: String) {
        val run = ProofExport.run(context, suite)
        Measures.describeDevice(run)
        val problems = cases.flatMap { case ->
            (1..REPEATS).mapNotNull { repeat ->
                val fiche = measure(case, null, File(run, "${case.id}--$repeat.json"))
                if (fiche.optBoolean(Fiche.ADMITTED)) null else "${case.id} ($repeat) : ${outcomes(fiche)}"
            }
        }
        assertWithMessage("issues hors de l'oracle").that(problems).isEmpty()
    }

    private fun measure(case: OracleCase, cancel: CancelPoint?, fiche: File) =
        Measures.measure(MeasureRequest(case, Corpus.file(case.input), cancel, fiche))

    private fun outcomes(fiche: JSONObject) =
        Stage.entries.mapNotNull { fiche.optJSONObject(it.name)?.optString(Fiche.OUTCOME) }.joinToString(" puis ")

    private companion object {
        const val MEASURES = "mesures"
        const val SYNTHETIC = "mesures-synthetiques"
        const val CANCELLATIONS = "annulations-mesurees"
        const val REPEATS = 3
    }
}
