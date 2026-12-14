package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.DocumentRight
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.Before
import org.junit.Test
import java.util.UUID

/**
 * Le vrai service, dans `:pdf` (D-060, décision 9) : le client s'y lie comme l'appli le fera, et chaque demande y trouve
 * son outil réel, que la garde juge. La forme de son manifeste est gardée par la CI (`tools/check-manifest-shape.py`) ;
 * ici se voit le processus où il tourne.
 */
internal class EngineServiceTest : FrontierHarness(EngineService::class.java) {
    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
    }

    /**
     * Chaque rotation tourne chaque page de ce qu'elle demande, en plus de la rotation propre de la page (90, 180 et
     * 270 degrés) : le répartiteur donne à Pivoter la rotation de la demande. La tâche a tourné dans `:pdf`, pas dans
     * le processus du test.
     */
    @Test
    fun eachRotationTurnsEveryPageByWhatItAsksInThePdfProcess() {
        val input = Corpus.file(ROTATED)
        val before = rotationsOf(input.readBytes())

        for (rotation in Rotation.entries) {
            val workspace = newWorkspace()
            val outcome = outcome(RotatePages(InputRef(0), workspace, rotation), opener(input))

            assertWithMessage("$rotation").that(outcome).isInstanceOf(Outcome.Done::class.java)
            assertWithMessage("$rotation").that(rotationsOf(outputIn(workspace)))
                .isEqualTo(before.map { Math.floorMod(it + rotation.degrees, FULL_TURN) })
        }
        assertThat(pidOf(PDF)).isNotNull()
    }

    /** Un document dont les droits refusent l'assemblage est refusé au plan : la garde juge la modification de Pivoter. */
    @Test
    fun aDocumentWhoseRightsForbidAssemblingIsRefusedAtThePlan() {
        val plan = plan(RotatePages(InputRef(0), newWorkspace(), Rotation.QUARTER), opener(Corpus.file(NO_ASSEMBLY)))

        assertThat(plan).isEqualTo(Outcome.Refused(listOf(Refusal.RightDenied(DocumentRight.MODIFY_ASSEMBLY))))
    }

    /** Un espace de travail vide, comme l'appli le crée pour une demande ; la fin du test le supprime. */
    private fun newWorkspace(): WorkspaceRef = WorkspaceRef("tache-${UUID.randomUUID()}").also { workspace ->
        check(directoryOf(workspace).mkdirs()) { "espace de travail non créé" }
        removedAtTheEnd(workspace)
    }

    private fun rotationsOf(document: ByteArray): List<Int> = PDDocument.load(document).use { pdf ->
        pdf.pages.map { it.rotation }
    }

    private companion object {
        /** Trois pages tournées de 90, 180 et 270 degrés. */
        const val ROTATED = "rotation-crop.pdf"

        /** Chiffré, sans mot de passe utilisateur, dont les droits refusent l'assemblage. */
        const val NO_ASSEMBLY = "chiffre-proprietaire-seul.pdf"

        const val FULL_TURN = 360
        const val PDF = ":pdf"
    }
}
