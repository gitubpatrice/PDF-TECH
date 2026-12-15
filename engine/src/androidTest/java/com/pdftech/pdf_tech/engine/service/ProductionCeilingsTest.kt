package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.measure.MeasureCorpus
import com.pdftech.pdf_tech.engine.measure.Measures
import org.junit.Test
import java.io.File

/**
 * Les paires de plafonds de production (D-061, E3.3, précisions de conception, point 7) : chaque cas du corpus de mesure
 * (chaque plafond de `Limits.ROTATE` atteint, puis dépassé d'un cran) joué une fois par le vrai service, dans le `:pdf`
 * de l'APK de mesure, et jugé par [OracleCaseHarness]. Les tests de frontière jouent sur de petits plafonds de test ;
 * seule cette paire prouve que les valeurs de production sont celles qui tiennent.
 *
 * Il tourne comme les mesures : sur demande (`-e mesures 1`), jamais dans un APK debuggable. Seules les fiches
 * s'exportent, dans `partie-e/plafonds/` : ni les entrées ni les sorties, qui vont jusqu'à 200 Mio. Un manque de mémoire
 * dans `:pdf` donne `Failed(OutOfMemory)`, une issue hors de l'oracle : la paire est rouge là où le plafond ne tient pas.
 */
internal class ProductionCeilingsTest : OracleCaseHarness() {
    @Test
    fun eachProductionCeilingIsReachedThenRefusedOneStepAboveByTheRealService() {
        Measures.assumeAsked()
        Measures.requireNotDebuggable()
        MeasureCorpus.requireProductionCeilings()
        MeasureCorpus.assumeOnTheDevice()
        val run = ProofExport.run(context, EXPORT)
        Measures.describeDevice(run)
        // Chaque espace s'efface une fois jugé : les sorties vont jusqu'à 200 Mio, le disque ne les tient pas toutes.
        val fiches = MeasureCorpus.cases.map { case ->
            val (fiche, workspace) = played(case)
            directoryOf(workspace).deleteRecursively()
            fiche
        }
        ProofExport.write(File(run, FICHES), fiches.map(CaseFiche::json))
        assertEachCaseHeld(fiches)
    }

    private companion object {
        const val EXPORT = "plafonds"
        const val FICHES = "fiches.json"
    }
}
