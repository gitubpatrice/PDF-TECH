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
 * Les mesures de Pivoter (D-061, E3), sur demande seulement (`-e mesures 1`), dans l'APK non debuggable
 * (`-Ppdftech.mesures=true`). Chaque mesure tourne dans un processus neuf ; sa fiche s'exporte dans `partie-e/mesures/`,
 * `partie-e/mesures-synthetiques/`, `partie-e/annulations-mesurees/`, `partie-e/lest/` ou `partie-e/copie/`, avec
 * l'appareil qui l'a prise (`appareil.json`), que `adb pull` rapatrie et que `tools/mesures_pivoter.py` lit (sauf les
 * fiches sous lest, dont les durées ne valent rien). Le test n'affirme que ce qui doit tenir : chaque issue est celle de
 * l'oracle, chaque annulation annule, chaque besoin en tas tient dans la moitié du tas, chaque livraison d'une entrée
 * donne la même empreinte. `-e cas <texte>` restreint chaque test aux cas dont le nom le contient ([Measures.selected]).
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

    /**
     * Le besoin en tas de chaque document qui va jusqu'à l'écriture (E3.3) : un cas par fichier, du corpus de mesure et
     * du corpus réel, cherché par le lest ([HeapNeed]). Chaque essai passe ou manque de mémoire, rien d'autre. Chaque
     * besoin tient dans la moitié du tas (D-057, point 10) : la marge vaut pour chaque plafond seul, et un document au
     * plafond de deux à la fois tient dans le tas entier (E3.5). Le résumé s'exporte avec les fiches (`besoins.json`).
     */
    @Test
    fun eachDocumentThatWritesNeedsAtMostHalfTheHeap() {
        MeasureCorpus.requireProductionCeilings()
        MeasureCorpus.assumeOnTheDevice()
        CorpusPart.REAL.assumeOnTheDevice()
        val run = ProofExport.run(context, BALLAST)
        Measures.describeDevice(run)
        val maxMemory = Runtime.getRuntime().maxMemory()
        val heapMiB = (maxMemory / MIB).toInt()
        val cases = Measures.selected(
            (MeasureCorpus.cases + PivoterOracle.cases(CorpusPart.REAL)).filter(OracleCase::writes).distinctBy(OracleCase::input),
        )
        val needs = cases.associateWith { case ->
            HeapNeed.search(heapMiB) { ballast ->
                val fiche = measure(case, File(run, "${case.id}--lest-$ballast.json"), MeasureConditions(ballastMiB = ballast))
                assertWithMessage("tas du processus de mesure").that(fiche.getLong(Fiche.MAX_MEMORY)).isEqualTo(maxMemory)
                HeapNeed.trialOf(fiche)
            }
        }
        val summary = needs.map { (case, need) -> need.json().put("case", case.id).put("input", case.input) }
        File(run, NEEDS).writeText(JSONObject().put("heap_mib", heapMiB).put("needs", JSONArray(summary)).toString(1))

        val disturbed = needs.filterValues { it is HeapNeed.Need.Disturbed }.map { (case, need) -> "${case.id} : $need" }
        assertWithMessage("essais troublés : ni l'issue de l'oracle ni un manque de mémoire, ou un lest non tenu")
            .that(disturbed).isEmpty()
        val short = needs.filterNot { (case, need) -> need.holds(marginOf(case)) }.map { (case, need) -> "${case.id} : $need" }
        assertWithMessage("besoin au-delà de sa part du tas ($heapMiB Mio)").that(short).isEmpty()
    }

    /**
     * La copie de l'entrée livrée par le fournisseur du corpus, dans un autre processus (E3.4) : en fichier et en tube, à
     * côté de l'ouverture directe, `check` seul, trois fois chacune. Les documents : le corpus réel, et le plus gros
     * fichier du corpus de mesure qui va jusqu'à l'écriture (l'entrée au plafond). Chaque plan est celui de l'oracle, et
     * les livraisons d'un document donnent au plan la même empreinte : un tube tronqué ou mal relu la changerait.
     */
    @Test
    fun eachDeliveryOfADocumentGivesItsPlanTheSameFingerprint() {
        MeasureCorpus.requireProductionCeilings()
        MeasureCorpus.assumeOnTheDevice()
        CorpusPart.REAL.assumeOnTheDevice()
        val run = ProofExport.run(context, COPY)
        Measures.describeDevice(run)
        val largest = MeasureCorpus.cases.filter(OracleCase::writes).maxBy { Corpus.file(it.input).length() }
        val cases = Measures.selected((PivoterOracle.cases(CorpusPart.REAL) + largest).distinctBy(OracleCase::input))
        val problems = cases.flatMap { case ->
            val fiches = Delivery.entries.flatMap { delivery ->
                (1..REPEATS).map { repeat ->
                    val fiche = File(run, "${case.id}--${delivery.name.lowercase()}-$repeat.json")
                    measure(case, fiche, MeasureConditions(delivery = delivery, lastStage = Stage.CHECK))
                }
            }
            val outside = fiches.filterNot { it.optBoolean(Fiche.ADMITTED) }
                .map { "${case.id} (${it.getString(Fiche.DELIVERY)}) : ${outcomes(it)}" }
            val fingerprints = fiches.map { it.optString(Fiche.FINGERPRINT) }.toSet()
            outside + listOfNotNull(fingerprints.takeIf { it.size > 1 }?.let { "${case.id} : empreintes $it" })
        }
        assertWithMessage("plans hors de l'oracle, ou empreintes qui changent avec la livraison").that(problems).isEmpty()
    }

    @Test
    fun eachFamilyCancelledAsItEntersEachPhase() {
        CorpusPart.entries.forEach(CorpusPart::assumeOnTheDevice)
        val run = ProofExport.run(context, CANCELLATIONS)
        Measures.describeDevice(run)
        val cancels = Stage.entries.flatMap { stage -> stage.starts().map { (phase, _) -> CancelPoint(stage, phase) } }
        val families = Measures.selected(CorpusPart.entries.flatMap { PivoterOracle.families(it).values })
        val problems = families.flatMap { case ->
            cancels.mapNotNull { cancel ->
                val fiche = measure(case, File(run, "${case.id}--${cancel.stage}-${cancel.phase}.json"), MeasureConditions(cancel = cancel))
                val outcome = fiche.optJSONObject(cancel.stage.name)?.optString(Fiche.OUTCOME)
                if (outcome == Fiche.CANCELLED) null else "${case.id} à $cancel : $outcome"
            }
        }
        assertWithMessage("annulations sans effet").that(problems).isEmpty()
    }

    private fun measureEachThreeTimes(cases: List<OracleCase>, suite: String) {
        val run = ProofExport.run(context, suite)
        Measures.describeDevice(run)
        val problems = Measures.selected(cases).flatMap { case ->
            (1..REPEATS).mapNotNull { repeat ->
                val fiche = measure(case, File(run, "${case.id}--$repeat.json"))
                if (fiche.optBoolean(Fiche.ADMITTED)) null else "${case.id} ($repeat) : ${outcomes(fiche)}"
            }
        }
        assertWithMessage("issues hors de l'oracle").that(problems).isEmpty()
    }

    private fun measure(case: OracleCase, fiche: File, conditions: MeasureConditions = MeasureConditions()) =
        Measures.measure(MeasureRequest(case, Corpus.file(case.input), fiche, conditions))

    private fun outcomes(fiche: JSONObject) = Fiche.outcomes(fiche).joinToString(" puis ")

    private fun marginOf(case: OracleCase) =
        if (MeasureCorpus.combines(case.input)) HeapNeed.WHOLE_HEAP else HeapNeed.MARGIN_OF_TWO

    private companion object {
        const val MEASURES = "mesures"
        const val SYNTHETIC = "mesures-synthetiques"
        const val CANCELLATIONS = "annulations-mesurees"
        const val BALLAST = "lest"
        const val NEEDS = "besoins.json"
        const val COPY = "copie"
        const val MIB = 1L shl 20
        const val REPEATS = 3
    }
}
