package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.contract.AllowedChanges
import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.DocumentRight
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Notice
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Passwords
import com.pdftech.pdf_tech.engine.contract.Plan
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.SaveMode
import com.pdftech.pdf_tech.engine.document.openedWithOwnerPassword
import com.pdftech.pdf_tech.engine.job.InputCopy
import com.pdftech.pdf_tech.engine.write.Workspace
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.experimental.xor

/**
 * Les deux étapes d'une tâche sur un document, de part et d'autre de la frontière (docs/03-ARCHITECTURE.md §5 et §6,
 * D-056, D-057) : `check` copie l'entrée, la juge, et rend ses termes et son empreinte ; `run` rejuge la copie, refuse
 * ce qui a changé ou n'est pas accepté, et enregistre selon la garde. L'espace de travail, ce qu'il garde et ce qu'il
 * perd, vu après chaque étape ([FrontierHarness]).
 */
internal class DocumentStageTest : FrontierHarness() {

    /**
     * `check` rend les termes et l'empreinte de l'entrée, et n'écrit que sa copie, dans `input/` : la sonde n'a pas
     * tourné, et `scratch/` est vide.
     */
    @Test
    fun aPlanCrossesWithItsTermsAndWritesOnlyTheCopyOfItsInput() {
        val workspace = workspaceOf(Probe.DONE)
        val input = Corpus.file(APPEND_ONLY).readBytes()

        val plan = (plan(Probe.DONE.request(workspace), opener(Corpus.file(APPEND_ONLY))) as Outcome.Done).value

        assertThat(plan.terms).isEqualTo(PlanTerms(consequences = setOf(Consequence.HistoryKept)))
        assertThat(plan.fingerprint).isEqualTo(fingerprintOf(input))
        assertThat(contentsOf(workspace)).containsExactly(ProbeTools.BEHAVIOUR, Workspace.SCRATCH, Workspace.INPUT)
        assertThat(File(directoryOf(workspace), Workspace.INPUT).list()).asList().containsExactly(InputCopy.NAME)
        assertThat(copyIn(workspace).readBytes()).isEqualTo(input)
        assertThat(scratchOf(workspace)).isEmpty()
        assertThat(ranIn(workspace)).isFalse()
    }

    /** Une conséquence que l'utilisateur n'a pas acceptée refuse l'exécution : l'outil ne tourne pas. */
    @Test
    fun aConsequenceNotAcceptedRefusesTheRunAndTheToolNeverRuns() {
        val workspace = workspaceOf(Probe.DONE)
        val inputs = opener(Corpus.file(APPEND_ONLY))
        val plan = (plan(Probe.DONE.request(workspace), inputs) as Outcome.Done).value

        assertThat(finished(events(plan.accept(emptySet()), inputs)))
            .isEqualTo(Outcome.Refused(listOf(Refusal.NeedsConsent(setOf(Consequence.HistoryKept)))))
        assertThat(ranIn(workspace)).isFalse()

        assertThat(finished(events(plan.accept(setOf(Consequence.HistoryKept)), inputs)))
            .isInstanceOf(Outcome.Done::class.java)
        assertThat(ranIn(workspace)).isTrue()
    }

    /**
     * Le fichier change entre le plan et l'exécution : `run` exécute la copie que `check` a jugée, pas le fichier tel
     * qu'il est devenu, et ne le rouvre pas (D-057). Ce que l'utilisateur a vu est ce qui est écrit.
     */
    @Test
    fun aDocumentThatChangedSinceItsPlanIsWrittenAsItWasJudged() {
        val judged = Corpus.file(APPEND_ONLY).readBytes()
        val file = changing(judged)
        val workspace = workspaceOf(Probe.DONE)
        val (asked, inputs) = counting(opener(file))
        val plan = (plan(Probe.DONE.request(workspace), inputs) as Outcome.Done).value

        file.writeBytes(Corpus.file(CERTIFIED).readBytes())

        assertThat(finished(events(plan.acceptingAll(), inputs))).isInstanceOf(Outcome.Done::class.java)
        assertThat(outputIn(workspace).startsWith(judged)).isTrue()
        assertThat(asked.get()).isEqualTo(1)
    }

    /**
     * La copie perdue (espace recréé, copie interrompue), `run` recopie le fichier tel qu'il est, et le rejuge. Refusé,
     * il dit ses motifs ; autre que celui du plan, même jugé pareil, le plan a changé, avant tout accord manquant ; et
     * l'outil ne tourne pas. Le fichier redevenu celui du plan s'exécute.
     */
    @Test
    fun aDocumentWhoseCopyIsLostIsCopiedAgainAndJudgedAgain() {
        val original = document.readBytes()
        val file = changing(original)
        val workspace = workspaceOf(Probe.DONE)
        val inputs = opener(file)
        val plan = (plan(Probe.DONE.request(workspace), inputs) as Outcome.Done).value
        assertThat(plan.terms).isEqualTo(PlanTerms())
        val changes = mapOf(
            CERTIFIED to Outcome.Refused(listOf(Refusal.Certified(AllowedChanges.NONE))),
            SIGNED to Outcome.Refused(listOf(Refusal.PlanChanged)),
            APPEND_ONLY to Outcome.Refused(listOf(Refusal.PlanChanged)),
            SAME_TERMS to Outcome.Refused(listOf(Refusal.PlanChanged)),
        )

        for ((changed, refused) in changes) {
            file.writeBytes(Corpus.file(changed).readBytes())
            loseTheCopyIn(workspace)

            assertThat(finished(events(plan.accept(emptySet()), inputs))).isEqualTo(refused)
        }
        assertThat(ranIn(workspace)).isFalse()

        file.writeBytes(original)
        loseTheCopyIn(workspace)
        assertThat(finished(events(plan.accept(emptySet()), inputs))).isInstanceOf(Outcome.Done::class.java)
    }

    /**
     * Une copie qui n'a plus l'empreinte du plan, même de taille égale (un octet changé dans l'espace), n'est pas
     * exécutée : `run` recopie l'entrée.
     */
    @Test
    fun aCopyThatLostTheFingerprintOfItsPlanIsMadeAgain() {
        val workspace = workspaceOf(Probe.DONE)
        val (asked, inputs) = counting(readsDocument)
        val plan = (plan(Probe.DONE.request(workspace), inputs) as Outcome.Done).value
        val altered = copyIn(workspace).readBytes()
        altered[altered.size / 2] = altered[altered.size / 2] xor 1
        copyIn(workspace).writeBytes(altered)

        assertThat(finished(events(plan.acceptingAll(), inputs))).isInstanceOf(Outcome.Done::class.java)
        assertThat(asked.get()).isEqualTo(2)
        assertThat(copyIn(workspace).readBytes()).isEqualTo(document.readBytes())
    }

    /**
     * Des termes autres que ceux du moteur, avec l'empreinte du plan : `run` refuse, le plan a changé, avant tout
     * accord manquant. Une conséquence de moins, un avis de plus, une conséquence de plus : l'utilisateur voit
     * exactement ce qui sera fait.
     */
    @Test
    fun aPlanWhoseTermsAreNotTheEnginesIsRefused() {
        val workspace = workspaceOf(Probe.DONE)
        val inputs = opener(Corpus.file(APPEND_ONLY))
        val plan = (plan(Probe.DONE.request(workspace), inputs) as Outcome.Done).value
        val kept = setOf(Consequence.HistoryKept)
        val altered = listOf(
            PlanTerms(),
            PlanTerms(kept, setOf(Notice.SignedRevisionKept)),
            PlanTerms(kept + Consequence.SignatureLost),
        )

        for (terms in altered) {
            val other = Plan(plan.request, terms, plan.fingerprint)

            assertThat(finished(events(other.accept(terms.consequences), inputs)))
                .isEqualTo(Outcome.Refused(listOf(Refusal.PlanChanged)))
        }
        assertThat(ranIn(workspace)).isFalse()

        assertThat(finished(events(plan.acceptingAll(), inputs))).isInstanceOf(Outcome.Done::class.java)
    }

    /**
     * Un plan relancé (son issue perdue, `:pdf` mort après le renommage de la sortie) réécrit sa sortie : `run` vide
     * `out/` d'abord.
     */
    @Test
    fun aPlanRunAgainWritesItsOutputAfresh() {
        val workspace = workspaceOf(Probe.DONE)
        val plan = (plan(Probe.DONE.request(workspace)) as Outcome.Done).value

        repeat(2) { assertThat(finished(events(plan.acceptingAll()))).isInstanceOf(Outcome.Done::class.java) }

        assertThat(File(directoryOf(workspace), Workspace.OUT).list()).asList().containsExactly(OUTPUT)
    }

    /** L'accord peut dépasser les termes : ce qu'il porte de plus, la porte le lit (§5). */
    @Test
    fun aConsentLargerThanTheTermsIsEnough() {
        val plan = (plan(request(Probe.DONE)) as Outcome.Done).value
        assertThat(plan.terms).isEqualTo(PlanTerms())

        assertThat(finished(events(plan.accept(setOf(Consequence.SignatureLost)))))
            .isInstanceOf(Outcome.Done::class.java)
    }

    /**
     * Le document s'enregistre dans le mode que la garde a choisi (D-049) : un ajout commence par les octets mêmes de
     * l'entrée, une réécriture non.
     */
    @Test
    fun eachDocumentIsWrittenInTheModeTheGuardChose() {
        val modes = mapOf(PLAIN to SaveMode.FULL, APPEND_ONLY to SaveMode.INCREMENTAL)

        for ((file, mode) in modes) {
            val workspace = workspaceOf(Probe.DONE)

            assertThat(outcome(Probe.DONE.request(workspace), opener(Corpus.file(file))))
                .isInstanceOf(Outcome.Done::class.java)

            val output = outputIn(workspace)
            assertThat(output.startsWith(PDF_HEADER)).isTrue()
            assertThat(output.startsWith(Corpus.file(file).readBytes())).isEqualTo(mode == SaveMode.INCREMENTAL)
        }
    }

    @Test
    fun aDocumentTheGuardRefusesGetsNoPlan() {
        assertThat(outcome(request(Probe.DONE), opener(Corpus.file(CERTIFIED))))
            .isEqualTo(Outcome.Refused(listOf(Refusal.Certified(AllowedChanges.NONE))))
    }

    /** Sans mot de passe, le document le réclame ; avec celui de l'utilisateur, il s'ouvre, et ses droits sont jugés. */
    @Test
    fun thePasswordCrossesWithTheRequest() {
        val inputs = opener(Corpus.file(ENCRYPTED))
        val user = Password(checkNotNull(Corpus.facts.getValue(ENCRYPTED).encryption?.user))

        assertThat(outcome(request(Probe.DONE), inputs)).isEqualTo(Outcome.Refused(listOf(Refusal.PasswordRequired)))
        assertThat(outcome(request(Probe.DONE, passwords = Passwords(user)), inputs))
            .isEqualTo(Outcome.Refused(listOf(Refusal.RightDenied(DocumentRight.MODIFY_ASSEMBLY))))
    }

    /**
     * Un AES-256 à réparer, donc à réécrire : son propriétaire ne suffit pas, les deux mots de passe si, et chacun ouvre
     * ensuite la sortie comme il ouvrait l'entrée (D-063, F5). Donnés l'un pour l'autre, ou le même deux fois, ils sont
     * refusés.
     */
    @Test
    fun bothPasswordsRepairWhatTheOwnersAloneCannot() {
        val inputs = opener(Corpus.file(ENCRYPTED_TO_REPAIR))
        val encryption = checkNotNull(Corpus.facts.getValue(ENCRYPTED).encryption)
        val user = Password(checkNotNull(encryption.user))
        val owner = Password(checkNotNull(encryption.owner))
        fun with(opening: Password, second: Password?) = request(Probe.DONE, passwords = Passwords(opening, second))

        val refused = listOf(owner to null, owner to owner, user to user, user to owner)
            .map { (opening, second) -> outcome(with(opening, second), inputs) }
        assertThat(refused).containsExactly(
            Outcome.Refused(listOf(Refusal.RepairNeedsBothPasswords)),
            Outcome.Refused(listOf(Refusal.WrongUserPassword)),
            Outcome.Refused(listOf(Refusal.NotTheOwnerPassword)),
            Outcome.Refused(listOf(Refusal.NotTheOwnerPassword)),
        ).inOrder()

        val repaired = with(owner, user)
        assertThat(outcome(repaired, inputs)).isInstanceOf(Outcome.Done::class.java)
        val output = outputIn(repaired.workspace)
        val openedAsOwner = listOf(owner, user).map { password ->
            PDDocument.load(output, password.text).use { it.openedWithOwnerPassword }
        }
        assertThat(openedAsOwner).containsExactly(true, false).inOrder()
        assertThrows(InvalidPasswordException::class.java) { PDDocument.load(output).close() }
    }

    /**
     * Ce que l'outil et PdfBox laissent dans `scratch/` (la sonde y laisse toujours un fichier, et le document ouvert
     * y déborde) est retiré à la fin de l'étape, quelle qu'en soit l'issue : une valeur, une exception, un refus de la
     * garde, une annulation.
     */
    @Test
    fun eachStageEmptiesTheScratchOfItsWorkspaceWhateverItsEnd() {
        val ends = listOf(
            Triple(Probe.DONE, document, Outcome.Done::class.java),
            Triple(Probe.BUG, document, Outcome.Failed::class.java),
            Triple(Probe.DONE, Corpus.file(CERTIFIED), Outcome.Refused::class.java),
        )
        for ((probe, file, end) in ends) {
            val workspace = workspaceOf(probe)

            assertThat(outcome(probe.request(workspace), opener(file))).isInstanceOf(end)

            assertThat(ranIn(workspace)).isEqualTo(end != Outcome.Refused::class.java)
            assertThat(scratchOf(workspace)).isEmpty()
        }

        val cancelled = workspaceOf(Probe.PATIENT)
        leaveOnFirstProgress(Probe.PATIENT, workspace = cancelled)

        assertThat(waitUntil(TIMEOUT_MILLIS) { scratchOf(cancelled).isEmpty() }).isTrue()
    }

    /**
     * Le document ouvert déborde dans le `scratch/` de sa demande, que la fin de l'étape vide (la sonde le regarde
     * pendant que le document est ouvert ; PdfBox n'a pas de mémoire dans `:probe`).
     */
    @Test
    fun anOpenDocumentSpillsIntoTheScratchOfItsRequest() {
        val workspace = workspaceOf(Probe.LOOKS_IN_SCRATCH)

        assertThat(outcome(Probe.LOOKS_IN_SCRATCH.request(workspace))).isInstanceOf(Outcome.Done::class.java)

        val spilled = seenIn(workspace)
        assertThat(spilled).hasSize(1)
        assertThat(spilled.single()).matches("PDFBox.*\\.tmp")
        assertThat(scratchOf(workspace)).isEmpty()
    }

    /** L'espace d'abord : sans lui, l'appli n'ouvre aucune entrée, et le moteur ne le crée pas. */
    @Test
    fun aRequestWhoseWorkspaceTheAppDidNotCreateIsAProgrammingError() {
        val asked = CopyOnWriteArrayList<InputRef>()
        val opener = InputOpener { input, _ ->
            asked += input
            InputOpening.Opened(ParcelFileDescriptor.open(document, ParcelFileDescriptor.MODE_READ_ONLY))
        }
        // Un nom neuf : un espace qu'un moteur fautif aurait créé avant ne fait ni passer ni échouer ce test ; s'il le
        // crée, tearDown le retire.
        val absent = WorkspaceRef("absent-${UUID.randomUUID()}").also(::removedAtTheEnd)

        assertThat(outcome(Probe.DONE.request(absent), opener)).isEqualTo(Outcome.Failed(Failure.Internal))
        assertThat(asked).isEmpty()
        assertThat(directoryOf(absent).exists()).isFalse()
    }

    /** Un fichier de l'appli, qui commence par [bytes], et que le test change entre les étapes. */
    private fun changing(bytes: ByteArray) = File(context.cacheDir, "changeant.pdf").apply { writeBytes(bytes) }

    /** La copie de `check` perdue, comme si l'appli avait recréé l'espace. */
    private fun loseTheCopyIn(workspace: WorkspaceRef) = check(copyIn(workspace).delete()) { "copie absente" }

    private companion object {
        /** Un AES-256 dont la table des références est fausse ; ses mots de passe sont ceux de tout le corpus. */
        const val ENCRYPTED_TO_REPAIR = "p6/chiffre-aes256-xref-faux.pdf"
        val PDF_HEADER = "%PDF-".toByteArray(Charsets.US_ASCII)
    }
}
