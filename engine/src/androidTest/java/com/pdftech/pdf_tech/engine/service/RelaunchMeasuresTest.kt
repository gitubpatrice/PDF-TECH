package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.measure.Measures
import org.json.JSONObject
import org.junit.Test
import java.io.File

/**
 * La relance de `:pdf` (D-061, E3.4, précisions de conception, point 5) : dix cas d'un petit document joués sur un
 * `:pdf` vivant, puis dix, chacun juste après l'arrêt de `:pdf` (`stopEngine`, comme le client après un manque de
 * mémoire), par le vrai service, à la grâce de production. Le délai du plan, de la demande au plan vu du client, est
 * celui que l'utilisateur attend ; avec l'arrêt, il compte le démarrage du processus, de PdfBox et du JIT.
 *
 * Il tourne comme les mesures : sur demande (`-e mesures 1`), jamais dans un APK debuggable. Les fiches s'exportent dans
 * `partie-e/relance/` (`relance.json`), que `tools/mesures_pivoter.py` lit. Le test affirme que chaque cas tient, et que
 * chaque plan d'après l'arrêt vient d'un `:pdf` neuf.
 */
internal class RelaunchMeasuresTest : OracleCaseHarness() {
    @Test
    fun eachPlanAfterAStoppedPdfIsMadeByAFreshPdf() {
        Measures.assumeAsked()
        Measures.requireNotDebuggable()
        val run = ProofExport.run(context, EXPORT)
        Measures.describeDevice(run)
        val case = PivoterOracle.cases(CorpusPart.VERSIONED).first { it.input == PLAIN && it.writes }
        // Le premier lancement de `:pdf`, et le code du client qui chauffe : hors de la mesure.
        played(case)
        val warm = List(REPEATS) { relaunch(case, afterStop = false) }
        val cold = List(REPEATS) { relaunch(case, afterStop = true) }
        ProofExport.write(File(run, FICHES), (warm + cold).map(Relaunch::json))

        assertEachCaseHeld((warm + cold).map(Relaunch::fiche))
        val stale = cold.filterNot(Relaunch::freshPdf).map { "pid ${it.pidBefore} puis ${it.pidAfter}" }
        assertWithMessage("plans d'après l'arrêt sans :pdf neuf").that(stale).isEmpty()
    }

    /** [case] joué, après l'arrêt de `:pdf` si [afterStop] ; le pid de `:pdf` avant l'arrêt et après le cas. */
    private fun relaunch(case: OracleCase, afterStop: Boolean): Relaunch {
        val before = pidOf(PDF)
        if (afterStop) stopEngine()
        val (fiche, _) = played(case)
        return Relaunch(fiche, afterStop, before, pidOf(PDF))
    }

    private class Relaunch(val fiche: CaseFiche, val afterStop: Boolean, val pidBefore: Int?, val pidAfter: Int?) {
        val freshPdf: Boolean get() = pidAfter != null && pidAfter != pidBefore

        fun json(): JSONObject = fiche.json()
            .put("after_stop", afterStop)
            .put("pid_before", pidBefore ?: JSONObject.NULL)
            .put("pid_after", pidAfter ?: JSONObject.NULL)
    }

    private companion object {
        const val EXPORT = "relance"
        const val FICHES = "relance.json"
        const val REPEATS = 10
    }
}
