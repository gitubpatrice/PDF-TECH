package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.AllowedChanges
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.write.Workspace
import org.junit.Test
import java.io.File

/**
 * Les plafonds de l'outil (R-13, D-060, décision 3), de bout en bout : la vraie tâche refuse sur la taille de l'entrée
 * avant de la copier, sur la structure de la copie avant PdfBox, à `check` comme à `run`, sur les pages avec les refus
 * de la garde, et sur la révision, seule, avant la place. La sonde ([Probe]) resserre un plafond de Pivoter ; elle ne
 * tourne jamais sur un document refusé.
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

    /** La sonde de [workspace] devient [probe] : le répartiteur la relit à chaque étape. */
    private fun becomes(workspace: WorkspaceRef, probe: Probe) =
        File(directoryOf(workspace), ProbeTools.BEHAVIOUR).writeText(probe.name)

    private fun tooLarge(kind: LimitKind, ceiling: Long) = Outcome.Refused(listOf(Refusal.TooLarge(kind, ceiling)))

    private companion object {
        const val KIB = 1024L

        /** Le plafond d'un chiffré de [Probe.TOO_BIG_IF_ENCRYPTED]. */
        const val ENCRYPTED_CEILING = 16 * KIB
    }
}
