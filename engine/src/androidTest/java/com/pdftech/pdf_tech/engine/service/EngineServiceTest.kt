package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.DocumentRight
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.Limits
import com.pdftech.pdf_tech.engine.document.heapBomb
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.Before
import org.junit.Test
import java.io.File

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

    /**
     * Un document qui épuise le tas de `:pdf` y finit en manque de mémoire (D-060, F2 ; D-061, E1, point 5), que rien
     * n'a jugé d'avance : ni un plafond ni un refus. Le client arrête alors `:pdf`, et la tâche suivante part dans un
     * neuf. L'espace de la tâche ne garde que la copie de l'entrée. `FrontierTest` prouve ce chemin par la sonde ; il
     * l'est ici par PdfBox, dans le vrai service.
     */
    @Test
    fun aDocumentThatExhaustsTheHeapFailsAndTheNextTaskRunsInAFreshEngine() {
        val rotated = opener(Corpus.file(ROTATED))
        assertThat(outcome(RotatePages(InputRef(0), newWorkspace(), Rotation.QUARTER), rotated))
            .isInstanceOf(Outcome.Done::class.java)
        val pid = checkNotNull(pidOf(PDF))
        val workspace = newWorkspace()
        val bomb = File.createTempFile(HEAP_BOMB, ".pdf", context.cacheDir)
        try {
            heapBomb(HEAP_BOMB_MIB, HEAP_BOMB_PADDING_MIB).write(bomb)
            // Le flux décodé et le bourrage tiennent sous le plafond de la mémoire de travail : rien ne la refuse avant.
            assertThat(Limits.ROTATE.working.of(bomb.length(), filed = 0).ceiling)
                .isAtLeast((HEAP_BOMB_MIB + HEAP_BOMB_PADDING_MIB + HEAP_BOMB_SLACK_MIB) * MIB)

            val planned = plan(RotatePages(InputRef(0), workspace, Rotation.QUARTER), opener(bomb), jobs, HEAP_BOMB_MILLIS)

            assertThat(planned).isEqualTo(Outcome.Failed(Failure.OutOfMemory))
        } finally {
            bomb.delete()
        }

        assertThat(AppFiles.inside(directoryOf(workspace)) - LEFT_BY_A_TASK).isEmpty()
        assertThat(outputsIn(workspace)).isEmpty()
        assertThat(outcome(RotatePages(InputRef(0), newWorkspace(), Rotation.QUARTER), rotated))
            .isInstanceOf(Outcome.Done::class.java)
        assertThat(pidOf(PDF)).isNotEqualTo(pid)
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

        const val HEAP_BOMB = "bombe-du-tas"

        /**
         * 56 Mio de `[]` : environ 850 Mio de tas dans PdfBox, bien plus que le plus grand tas d'une appli de nos
         * appareils (512 Mio, l'émulateur API 26, sans limite de croissance ; 256 sur le S9, 192 sur l'API 34).
         */
        const val HEAP_BOMB_MIB = 56

        /**
         * Le bourrage qui grossit le fichier de la bombe (E3.5) : la mémoire de travail de production, 4 octets par
         * octet plus 32 Mio, lui donne alors 80 Mio, pour 68 Mio de flux décodé et de bourrage.
         */
        const val HEAP_BOMB_PADDING_MIB = 12

        /** Ce que le plafond garde en plus de la bombe : les pages par flux, et ce qu'en lit PdfBox à côté. */
        const val HEAP_BOMB_SLACK_MIB = 4

        const val MIB = 1L shl 20

        /**
         * Le délai du plan de la bombe, qui suit ce que PdfBox analyse et non la taille du fichier. Sous Android 8, ART
         * ne lève le manque qu'après une série de ramasse-miettes complets à la limite du tas : 37 s mesurées sur
         * l'émulateur API 26 seul, contre 8 à 24 s sur l'API 34 et 10 s sur le S9 (D-061). Plusieurs fois autant, pour
         * trois appareils qui tournent ensemble.
         */
        const val HEAP_BOMB_MILLIS = 180_000L
    }
}
