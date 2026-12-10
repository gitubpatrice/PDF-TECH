package com.pdftech.pdf_tech.engine.service

import android.system.Os
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.write.Ballast
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.onEmulator
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.random.Random

/**
 * La place sur le téléphone (R-20, D-057 partie B, docs/03-ARCHITECTURE.md §6 et §7) : ce qui ne tiendra pas est refusé
 * d'avance (`NotEnoughSpace`), avant la copie comme avant la sortie, et rien n'est écrit ; un disque qui se remplit
 * malgré tout en cours de route est l'échec `StorageFull`, jamais un refus du document, et l'étape rend la place
 * qu'elle a prise ([FrontierHarness]).
 *
 * Les tests qui lestent ou remplissent le disque ne tournent que sur un émulateur ([onEmulator]). Leur document pèse
 * [LARGE_BYTES] : `:probe` n'a pas de mémoire pour PdfBox, et l'ouverture en recopie les flux dans `scratch/`, autant
 * que la copie ; un lest qui laisse un multiple de [LARGE_BYTES] dit donc d'avance laquelle des trois places manque.
 */
internal class SpaceTest : FrontierHarness() {

    /** Une sortie plus grande que tout disque : le plan la refuse, sans que l'outil tourne ni que rien sorte. */
    @Test
    fun anOutputNoDiskCanHoldIsRefusedByThePlan() {
        val workspace = workspaceOf(Probe.HUGE_REVISION)

        val missing = missingBytes(plan(Probe.HUGE_REVISION.request(workspace)))

        assertThat(missing).isAtLeast(Probe.HUGE_REVISION.addedBytes - context.noBackupFilesDir.totalSpace)
        assertThat(ranIn(workspace)).isFalse()
        assertThat(outputsIn(workspace)).isEmpty()
    }

    /**
     * Une erreur d'écriture qui dit le disque plein (la vraie `ErrnoException` d'`IoBridge`, enveloppée deux fois) est
     * l'échec `StorageFull`, pas `Internal`, et ne laisse aucune sortie : sur tout appareil, sans rien remplir.
     */
    @Test
    fun aDiskFullErrorIsAFailureThatLeavesNoOutput() {
        val workspace = workspaceOf(Probe.DISK_FULL)

        assertThat(outcome(Probe.DISK_FULL.request(workspace))).isEqualTo(Outcome.Failed(Failure.StorageFull))
        assertThat(ranIn(workspace)).isTrue()
        assertThat(outputsIn(workspace)).isEmpty()
        assertThat(scratchOf(workspace)).isEmpty()
    }

    /**
     * Le disque se remplit pour de bon pendant `run` (la sonde prend toute la place, la réserve d'Android comprise) :
     * l'enregistrement échoue, c'est `StorageFull` ; aucune sortie, ni finie ni en cours, et la fin de l'étape rend la
     * place que la sonde a prise dans `scratch/`.
     */
    @Test
    fun aDiskThatFillsDuringTheRunFailsTheJobAndTheStageGivesTheRoomBack() {
        assumeTrue("disque rempli sur un émulateur seulement", onEmulator())
        val workspace = workspaceOf(Probe.FILLS_DISK)
        val before = freeBytes()

        assertThat(outcome(Probe.FILLS_DISK.request(workspace))).isEqualTo(Outcome.Failed(Failure.StorageFull))

        assertThat(ranIn(workspace)).isTrue()
        assertThat(outputsIn(workspace)).isEmpty()
        assertThat(scratchOf(workspace)).isEmpty()
        assertThat(freeBytes()).isAtLeast(before - SLACK_BYTES)
    }

    /**
     * Le document ne tient pas sur le disque : sa copie est refusée seule (rien n'a été lu), avec ce qui manque, et
     * `input/` ne garde rien, ni copie ni copie en cours.
     */
    @Test
    fun aCopyThatDoesNotFitIsRefusedAloneAndNothingIsCopied() {
        assumeTrue("lest sur un émulateur seulement", onEmulator())
        withLargeDocument { large ->
            Ballast(context).use { ballast ->
                val workspace = workspaceOf(Probe.DONE)
                ballast.leave(LARGE_BYTES / 2)

                val missing = missingBytes(plan(Probe.DONE.request(workspace), opener(large)))

                assertThat(missing).isIn(Range.closed(LARGE_BYTES / 4, LARGE_BYTES * 3 / 4))
                assertThat(File(directoryOf(workspace), Workspace.INPUT).list().orEmpty()).isEmpty()
            }
        }
    }

    /**
     * Le document ne tient pas sur le disque, et dépasse le plafond de taille de l'outil : il est refusé pour ce
     * plafond, seul, pas faute de place, que libérer ne servirait à rien (R-13, D-060, décision 3). Rien n'est copié.
     */
    @Test
    fun aDocumentOverItsCeilingIsRefusedForItRatherThanForRoom() {
        assumeTrue("lest sur un émulateur seulement", onEmulator())
        withLargeDocument { large ->
            Ballast(context).use { ballast ->
                val workspace = workspaceOf(Probe.TOO_BIG)
                ballast.leave(LARGE_BYTES / 2)

                assertThat(plan(Probe.TOO_BIG.request(workspace), opener(large)))
                    .isEqualTo(Outcome.Refused(listOf(Refusal.TooLarge(LimitKind.INPUT_BYTES, TOO_BIG_CEILING))))
                assertThat(File(directoryOf(workspace), Workspace.INPUT).list().orEmpty()).isEmpty()
            }
        }
    }

    /**
     * La copie tient, pas le débordement de l'ouverture : plafonné à la place que le disque peut encore accorder (D-059),
     * il s'arrête là, et c'est l'échec `StorageFull`. Sans plafond, il entamerait la réserve de stockage bas d'Android,
     * puis la sortie serait refusée faute de place. L'outil ne tourne pas, rien ne sort, et `scratch/` est vidé.
     */
    @Test
    fun anOpeningThatOverflowsBeyondTheRoomStopsAtItsCeiling() {
        assumeTrue("lest sur un émulateur seulement", onEmulator())
        withLargeDocument { large ->
            Ballast(context).use { ballast ->
                val workspace = workspaceOf(Probe.DONE)
                ballast.leave(LARGE_BYTES * 3 / 2)

                val outcome = plan(Probe.DONE.request(workspace), opener(large))

                assertThat(outcome).isEqualTo(Outcome.Failed(Failure.StorageFull))
                assertThat(ranIn(workspace)).isFalse()
                assertThat(outputsIn(workspace)).isEmpty()
                assertThat(scratchOf(workspace)).isEmpty()
            }
        }
    }

    /**
     * La sortie dépasse ce que la tâche a compté pour elle (la sonde ajoute 4 Mio au document, et en annonce 64 Kio) :
     * un défaut du moteur, l'échec `Internal`, jamais `StorageFull`, que libérer de la place ne corrigerait pas. La
     * sortie s'arrête à sa limite, et rien ne sort.
     */
    @Test
    fun anOutputBeyondItsCountIsAnInternalFailureThatLeavesNoOutput() {
        val workspace = workspaceOf(Probe.OUTGROWS_ITS_COUNT)

        assertThat(outcome(Probe.OUTGROWS_ITS_COUNT.request(workspace))).isEqualTo(Outcome.Failed(Failure.Internal))
        assertThat(ranIn(workspace)).isTrue()
        assertThat(outputsIn(workspace)).isEmpty()
        assertThat(scratchOf(workspace)).isEmpty()
    }

    /**
     * La copie tient, et le débordement de l'ouverture aussi, mais pas la sortie : le plan est refusé avec ce qui manque
     * pour elle, l'outil ne tourne pas, et rien ne sort. Seule la copie est écrite.
     */
    @Test
    fun anOutputThatDoesNotFitIsRefusedByThePlanWhichWritesOnlyTheCopy() {
        assumeTrue("lest sur un émulateur seulement", onEmulator())
        withLargeDocument { large ->
            Ballast(context).use { ballast ->
                val workspace = workspaceOf(Probe.DONE)
                ballast.leave(LARGE_BYTES * 5 / 2)

                val missing = missingBytes(plan(Probe.DONE.request(workspace), opener(large)))

                assertThat(missing).isIn(Range.closed(LARGE_BYTES / 4, LARGE_BYTES * 3 / 4))
                assertThat(copyIn(workspace).length()).isEqualTo(large.length())
                assertThat(ranIn(workspace)).isFalse()
                assertThat(outputsIn(workspace)).isEmpty()
            }
        }
    }

    /**
     * La place, là au plan, manque à l'exécution : `run` le refuse juste avant d'écrire, après le jugement et l'accord ;
     * l'outil ne tourne pas, et rien ne sort.
     */
    @Test
    fun anOutputThatNoLongerFitsAtTheRunIsRefusedBeforeTheToolRuns() {
        assumeTrue("lest sur un émulateur seulement", onEmulator())
        withLargeDocument { large ->
            Ballast(context).use { ballast ->
                val workspace = workspaceOf(Probe.DONE)
                val inputs = opener(large)
                val plan = (plan(Probe.DONE.request(workspace), inputs) as Outcome.Done).value
                // La copie de `check` est là : restent le débordement de l'ouverture et la sortie, LARGE_BYTES chacun.
                ballast.leave(LARGE_BYTES * 3 / 2)

                val missing = missingBytes(finished(events(plan.acceptingAll(), inputs)))

                assertThat(missing).isIn(Range.closed(LARGE_BYTES / 4, LARGE_BYTES * 3 / 4))
                assertThat(ranIn(workspace)).isFalse()
                assertThat(outputsIn(workspace)).isEmpty()
            }
        }
    }

    /** Ce qui manque, d'après le seul refus de [outcome], qui doit être `NotEnoughSpace`. */
    private fun missingBytes(outcome: Outcome<*>): Long {
        val reasons = (outcome as? Outcome.Refused)?.reasons
        assertThat(reasons).hasSize(1)
        assertThat(reasons!!.single()).isInstanceOf(Refusal.NotEnoughSpace::class.java)
        return (reasons.single() as Refusal.NotEnoughSpace).missingBytes
    }

    /** Les sorties de [workspace], finies ou en cours ; aucune si `out/` n'existe pas. */
    private fun outputsIn(workspace: WorkspaceRef): List<String> =
        File(directoryOf(workspace), Workspace.OUT).list().orEmpty().toList()

    /** La place libre du disque des espaces de travail, réserve d'Android comprise. */
    private fun freeBytes(): Long = Os.statvfs(context.noBackupFilesDir.path).let { it.f_bavail * it.f_frsize }

    /**
     * [test] sur un PDF sain d'une page, de [LARGE_BYTES] octets à peu près : un flux binaire sans filtre, que le
     * catalogue désigne, donc que PdfBox analyse, recopie dans `scratch/` et réécrit. Écrit à la main, sa table des
     * références juste ; hors du cache, et effacé à la fin.
     */
    private fun withLargeDocument(test: (File) -> Unit) {
        val file = File(context.noBackupFilesDir, "grand-${UUID.randomUUID()}.pdf")
        try {
            file.writeBytes(largeDocument())
            test(file)
        } finally {
            file.delete()
        }
    }

    private fun largeDocument(): ByteArray {
        val content = Random(SEED).nextBytes(LARGE_BYTES.toInt())
        val objects = listOf(
            ascii("<< /Type /Catalog /Pages 2 0 R /Lest 4 0 R >>"),
            ascii("<< /Type /Pages /Kids [3 0 R] /Count 1 >>"),
            ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>"),
            ascii("<< /Length ${content.size} >>\nstream\n") + content + ascii("\nendstream"),
        )
        val pdf = ByteArrayOutputStream()
        pdf.write(ascii("%PDF-1.7\n"))
        val offsets = objects.mapIndexed { index, body ->
            pdf.size().also { pdf.write(ascii("${index + 1} 0 obj\n") + body + ascii("\nendobj\n")) }
        }
        val table = pdf.size()
        val entries = offsets.joinToString("") { "%010d 00000 n \n".format(it) }
        pdf.write(
            ascii(
                "xref\n0 ${objects.size + 1}\n0000000000 65535 f \n$entries" +
                    "trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$table\n%%EOF\n",
            ),
        )
        return pdf.toByteArray()
    }

    private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII)

    private companion object {
        /** Assez pour que la dérive du disque d'un émulateur pendant un test (journaux…) ne compte pas. */
        const val LARGE_BYTES = 16L * 1024 * 1024
        const val SEED = 20_261_210

        /** Le plafond de taille de [Probe.TOO_BIG]. */
        const val TOO_BIG_CEILING = 1024L

        /** Ce que d'autres que le test peuvent écrire sur le disque pendant qu'il tourne. */
        const val SLACK_BYTES = 64L * 1024 * 1024
    }
}
