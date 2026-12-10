package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.AllowedChanges
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Admission
import com.pdftech.pdf_tech.engine.document.ChannelBytes
import com.pdftech.pdf_tech.engine.document.ChannelReads
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf.Table
import com.pdftech.pdf_tech.engine.write.Workspace
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

/**
 * Les plafonds de l'outil (R-13, D-060, décisions 3 et 4), de bout en bout : la vraie tâche refuse sur la taille de
 * l'entrée avant de la copier, sur la structure de la copie avant PdfBox, à `check` comme à `run`, sur les pages avec
 * les refus de la garde, sur la révision, seule, avant la place, et sur la mémoire de travail, à l'ouverture, au plan
 * comme pendant l'enregistrement, sans refuser des milliers de petits flux. La sonde ([Probe]) resserre un plafond de
 * Pivoter ; elle ne tourne jamais sur un document refusé.
 */
internal class CeilingsTest : FrontierHarness() {

    @Test
    fun anInputOverItsCeilingIsRefusedBeforeItIsCopied() {
        val workspace = workspaceOf(Probe.TOO_BIG)

        assertThat(plan(Probe.TOO_BIG.request(workspace))).isEqualTo(tooLarge(LimitKind.INPUT_BYTES, KIB))
        assertThat(File(directoryOf(workspace), Workspace.INPUT).list().orEmpty()).isEmpty()
    }

    /** Un chiffré trop grand est refusé avant PdfBox : son mot de passe n'est même pas demandé. */
    @Test
    fun anEncryptedDocumentOverItsCeilingIsRefusedBeforeItsPasswordIsAsked() {
        val workspace = workspaceOf(Probe.TOO_BIG_IF_ENCRYPTED)

        assertThat(plan(Probe.TOO_BIG_IF_ENCRYPTED.request(workspace), opener(Corpus.file(ENCRYPTED))))
            .isEqualTo(tooLarge(LimitKind.ENCRYPTED_INPUT_BYTES, ENCRYPTED_CEILING))
    }

    /** Le plafond d'un chiffré n'est pas celui d'un document en clair, plus lourd que lui. */
    @Test
    fun aClearDocumentIsNotHeldToTheCeilingOfAnEncryptedOne() {
        val workspace = workspaceOf(Probe.TOO_BIG_IF_ENCRYPTED)

        assertThat(document.length()).isGreaterThan(ENCRYPTED_CEILING)
        assertThat(outcome(Probe.TOO_BIG_IF_ENCRYPTED.request(workspace))).isInstanceOf(Outcome.Done::class.java)
        assertThat(ranIn(workspace)).isTrue()
    }

    @Test
    fun tooManyObjectsAreRefusedByThePlan() {
        val workspace = workspaceOf(Probe.TOO_MANY_OBJECTS)

        assertThat(plan(Probe.TOO_MANY_OBJECTS.request(workspace))).isEqualTo(tooLarge(LimitKind.OBJECTS, 1))
    }

    /** `run` relit les plafonds sur la copie qu'il rouvre : un plafond resserré depuis le plan refuse l'exécution. */
    @Test
    fun theStructureIsJudgedAgainAtTheRun() {
        val workspace = workspaceOf(Probe.DONE)
        val plan = (plan(Probe.DONE.request(workspace)) as Outcome.Done).value
        becomes(workspace, Probe.TOO_MANY_OBJECTS)

        assertThat(finished(events(plan.acceptingAll()))).isEqualTo(tooLarge(LimitKind.OBJECTS, 1))
        assertThat(ranIn(workspace)).isFalse()
    }

    /** La copie que `run` rouvre est rejugée comme une neuve : sa taille aussi. */
    @Test
    fun theSizeOfTheCopyIsJudgedAgainAtTheRun() {
        val workspace = workspaceOf(Probe.DONE)
        val plan = (plan(Probe.DONE.request(workspace)) as Outcome.Done).value
        becomes(workspace, Probe.TOO_BIG)

        assertThat(finished(events(plan.acceptingAll()))).isEqualTo(tooLarge(LimitKind.INPUT_BYTES, KIB))
        assertThat(ranIn(workspace)).isFalse()
    }

    /** Trop de pages : refusé avec ce que la garde refuse, tout à la fois (R-11). */
    @Test
    fun tooManyPagesAreRefusedWithWhatTheGuardRefuses() {
        val certified = workspaceOf(Probe.TOO_MANY_PAGES)
        val plain = workspaceOf(Probe.TOO_MANY_PAGES)

        assertThat(plan(Probe.TOO_MANY_PAGES.request(certified), opener(Corpus.file(CERTIFIED)))).isEqualTo(
            Outcome.Refused(listOf(Refusal.Certified(AllowedChanges.NONE), Refusal.TooLarge(LimitKind.PAGES, 1))),
        )
        assertThat(plan(Probe.TOO_MANY_PAGES.request(plain))).isEqualTo(tooLarge(LimitKind.PAGES, 1))
    }

    /**
     * Une révision trop grande pour la mémoire, et plus grande que tout disque : refusée seule, pour ce qu'elle est,
     * et pas faute de place. Un document réécrit ne tient pas de révision en mémoire : seule lui manque la place.
     */
    @Test
    fun aRevisionOverItsCeilingIsRefusedAloneBeforeTheRoomItNeeds() {
        val appended = workspaceOf(Probe.TOO_LARGE_A_REVISION)
        val rewritten = workspaceOf(Probe.TOO_LARGE_A_REVISION)

        assertThat(plan(Probe.TOO_LARGE_A_REVISION.request(appended), opener(Corpus.file(APPEND_ONLY))))
            .isEqualTo(tooLarge(LimitKind.REVISION_BYTES, 1))
        val refusals = (plan(Probe.TOO_LARGE_A_REVISION.request(rewritten)) as Outcome.Refused).reasons
        assertThat(refusals.single()).isInstanceOf(Refusal.NotEnoughSpace::class.java)
    }

    /** `run` remesure la révision avant d'écrire : un plafond resserré depuis le plan la refuse, l'outil ne tourne pas. */
    @Test
    fun theRevisionIsMeasuredAgainAtTheRun() {
        val workspace = workspaceOf(Probe.DONE)
        val inputs = opener(Corpus.file(APPEND_ONLY))
        val plan = (plan(Probe.DONE.request(workspace), inputs) as Outcome.Done).value
        becomes(workspace, Probe.TOO_LARGE_A_REVISION)

        assertThat(finished(events(plan.acceptingAll(), inputs))).isEqualTo(tooLarge(LimitKind.REVISION_BYTES, 1))
        assertThat(ranIn(workspace)).isFalse()
    }

    /**
     * Une bombe de décompression (D-060, décision 4) : quelques kilo-octets, qu'un flux d'objets déroule en 4 Mio à
     * l'ouverture. Sa mémoire de travail dépasse son plafond, relatif à sa taille : refusée par le plan pour lui, pas
     * faute de place, et l'outil ne tourne pas.
     */
    @Test
    fun aDecompressionBombIsRefusedByThePlanForItsWorkingMemory() = withBomb { bomb ->
        val workspace = workspaceOf(Probe.SMALL_WORKING_MEMORY)

        assertThat(plan(Probe.SMALL_WORKING_MEMORY.request(workspace), opener(bomb)))
            .isEqualTo(Outcome.Refused(listOf(workingCeilingOf(bomb, Probe.SMALL_WORKING_MEMORY))))
        assertThat(ranIn(workspace)).isFalse()
    }

    /** La même bombe, tenue par le plafond de Pivoter au plan, puis rejugée à `run` sous un plafond resserré. */
    @Test
    fun theWorkingMemoryIsJudgedAgainAtTheRun() = withBomb { bomb ->
        val workspace = workspaceOf(Probe.DONE)
        val inputs = opener(bomb)
        val plan = (plan(Probe.DONE.request(workspace), inputs) as Outcome.Done).value
        becomes(workspace, Probe.SMALL_WORKING_MEMORY)

        assertThat(finished(events(plan.acceptingAll(), inputs)))
            .isEqualTo(Outcome.Refused(listOf(workingCeilingOf(bomb, Probe.SMALL_WORKING_MEMORY))))
        assertThat(ranIn(workspace)).isFalse()
    }

    /**
     * Des milliers de petits flux, comme les apparences d'un formulaire : chacun tient dans la mémoire de travail de
     * PdfBox une page de 4 Kio, bien plus que ses octets. Le plafond les compte (D-060, décision 4) : le document tourne
     * sous la petite mémoire de [SMALL_WORKING], que ses pages dépasseraient sans ce compte.
     */
    @Test
    fun thousandsOfSmallStreamsFitTheWorkingMemoryThatCountsThem() = withWritten(smallStreams(), Table.CLASSIC) { file ->
        val probe = Probe.SMALL_WORKING_MEMORY
        val workspace = workspaceOf(probe)

        assertThat(SMALL_STREAMS * PAGE_BYTES).isGreaterThan(SMALL_WORKING.of(file.length(), filed = 0).ceiling)
        assertThat(outcome(probe.request(workspace), opener(file))).isInstanceOf(Outcome.Done::class.java)
        assertThat(ranIn(workspace)).isTrue()
    }

    /**
     * La mémoire de travail dépassée pendant la mesure du plan, l'erreur avalée : le plan la relève après coup, et
     * refuse pour elle ; il ne promet pas un enregistrement que PdfBox a fait mentir.
     */
    @Test
    fun aWorkingMemoryOutgrownDuringThePlanIsRefusedEvenIfSwallowed() {
        val probe = Probe.REVISES_BEYOND_ITS_WORKING_MEMORY
        val workspace = workspaceOf(probe)

        assertThat(plan(probe.request(workspace))).isEqualTo(Outcome.Refused(listOf(workingCeilingOf(document, probe))))
        assertThat(ranIn(workspace)).isFalse()
    }

    /**
     * Un outil qui crée, pendant l'enregistrement, plus que la mémoire de travail du document : refusé pour elle, même
     * si l'erreur a été avalée ; rien ne sort, et `scratch/` est vidé.
     */
    @Test
    fun aToolThatCreatesBeyondTheWorkingMemoryIsRefusedAndLeavesNoOutput() {
        val probe = Probe.CREATES_BEYOND_ITS_WORKING_MEMORY
        val workspace = workspaceOf(probe)

        assertThat(outcome(probe.request(workspace))).isEqualTo(Outcome.Refused(listOf(workingCeilingOf(document, probe))))
        assertThat(ranIn(workspace)).isTrue()
        assertThat(outputsIn(workspace)).isEmpty()
        assertThat(scratchOf(workspace)).isEmpty()
    }

    /** La sonde de [workspace] devient [probe] : le répartiteur la relit à chaque étape. */
    private fun becomes(workspace: WorkspaceRef, probe: Probe) =
        File(directoryOf(workspace), ProbeTools.BEHAVIOUR).writeText(probe.name)

    private fun tooLarge(kind: LimitKind, ceiling: Long) = Outcome.Refused(listOf(Refusal.TooLarge(kind, ceiling)))

    /** Le plafond de mémoire de travail que les plafonds de [probe] donnent à [file], tel que la tâche l'admet. */
    private fun workingCeilingOf(file: File, probe: Probe): Refusal.TooLarge =
        RandomAccessFile(file, "r").channel.use { channel ->
            val admission = probe.limits.admission(ChannelBytes(channel, ChannelReads()) {}) {}
            (admission as Admission.Admitted).working.exceeded
        }

    /**
     * [test] sur une bombe de décompression : un catalogue, et ses pages dans un flux d'objets compressé, l'objet des
     * pages suivi de [BOMB_BYTES] espaces, que PdfBox décode à l'ouverture.
     */
    private fun withBomb(test: (File) -> Unit) {
        val bomb = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
            .putStream(
                4,
                mapOf(
                    2 to "<< /Type /Pages /Kids [3 0 R] /Count 1 >>" + " ".repeat(BOMB_BYTES),
                    3 to "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>",
                ),
            )
        withWritten(bomb, Table.STREAM) { file ->
            assertThat(file.length()).isLessThan(BOMB_BYTES / BOMB_RATIO)
            test(file)
        }
    }

    /** Un catalogue qui désigne [SMALL_STREAMS] petits flux sans filtre, une page, et ses pages. */
    private fun smallStreams(): HandWrittenPdf {
        val numbers = FIRST_STREAM until FIRST_STREAM + SMALL_STREAMS
        val pdf = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R /Apparences [${numbers.joinToString(" ") { "$it 0 R" }}] >>")
            .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
            .put(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>")
        numbers.forEach { pdf.put(it, "<< /Length ${APPEARANCE.length} >>\nstream\n$APPEARANCE\nendstream") }
        return pdf
    }

    /** [test] sur [pdf], écrit avec [table] hors du cache, et effacé à la fin. */
    private fun withWritten(pdf: HandWrittenPdf, table: Table, test: (File) -> Unit) {
        val file = File(context.noBackupFilesDir, "plafond-${UUID.randomUUID()}.pdf")
        try {
            pdf.write(file, table)
            test(file)
        } finally {
            file.delete()
        }
    }

    private companion object {
        const val KIB = 1024L

        /** Le plafond d'un chiffré de [Probe.TOO_BIG_IF_ENCRYPTED]. */
        const val ENCRYPTED_CEILING = 16 * KIB

        /** Ce que la bombe déroule : plusieurs fois la mémoire de travail que [SMALL_WORKING] donne à un si petit fichier. */
        const val BOMB_BYTES = 4 * 1024 * 1024

        /** La bombe pèse moins d'un centième de ce qu'elle déroule. */
        const val BOMB_RATIO = 100L

        /** Une page de `ScratchFile` : ce que chaque flux tient au moins dans la mémoire de travail. */
        const val PAGE_BYTES = 4_096L

        /** Des petits flux : leurs pages font près de dix fois la mémoire de [SMALL_WORKING] sans leur compte. */
        const val SMALL_STREAMS = 3_000
        const val FIRST_STREAM = 4

        /** Une apparence minuscule, celle d'une case vide. */
        const val APPEARANCE = "q 1 0 0 1 0 0 cm Q"
    }
}
