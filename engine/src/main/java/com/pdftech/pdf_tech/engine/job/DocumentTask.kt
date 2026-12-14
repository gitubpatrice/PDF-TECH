package com.pdftech.pdf_tech.engine.job

import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.DocumentRequest
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputFingerprint
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.Admission
import com.pdftech.pdf_tech.engine.document.ChannelBytes
import com.pdftech.pdf_tech.engine.document.ChannelReads
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.Guard
import com.pdftech.pdf_tech.engine.document.InputReadException
import com.pdftech.pdf_tech.engine.document.Limit
import com.pdftech.pdf_tech.engine.document.Modification
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.Opening
import com.pdftech.pdf_tech.engine.document.TooLargeException
import com.pdftech.pdf_tech.engine.document.ToolLimits
import com.pdftech.pdf_tech.engine.document.Verdict
import com.pdftech.pdf_tech.engine.write.Edit
import com.pdftech.pdf_tech.engine.write.Revision
import com.pdftech.pdf_tech.engine.write.SavePlan
import com.pdftech.pdf_tech.engine.write.SaveScope
import com.pdftech.pdf_tech.engine.write.SaveSize
import com.tom_roush.pdfbox.pdmodel.PDDocument

/**
 * Ce qu'un outil sur un document reçoit pendant sa modification : de quoi s'annuler et dire où il en est, rien de
 * plus (D-057). Ni l'entrée, ni le mode d'enregistrement, ni la sortie : il ne lit que ce qui a été jugé, et
 * n'enregistre que selon la garde.
 */
internal interface ModifyScope {
    /** Sort de l'outil par [JobCancelledException] si la tâche est annulée. */
    fun checkpoint()

    /** [done] unités sur [total] (R-09) : monotone, sur un total fixe ; le contraire est une erreur de programmation. */
    fun progress(done: Int, total: Int)
}

/**
 * Un outil qui modifie un document : il reçoit le document ouvert et jugé, et le modifie (D-057). La tâche l'enregistre
 * ensuite selon le mode que la garde a choisi (D-049, D-056).
 *
 * Un outil atteint les pages par [com.pdftech.pdf_tech.engine.document.PageTree], jamais par `PDDocument.getPages`
 * ni `getPage` : PdfBox y pose `/Type /Page` à chaque page parcourue qui ne l'a pas (`PDPageTree.sanitizeType`), un
 * changement que l'outil n'annonce pas, et que l'enregistrement incrémental refuse en erreur interne.
 */
internal interface DocumentTool {
    fun modify(document: PDDocument, scope: ModifyScope)

    /**
     * Ce que [modify] changera de [document], et ce qu'il y ajoutera, annoncé avant de modifier (R-20, D-060, décision
     * 7) : l'outil sait ce qu'il change (Pivoter : ses pages). La tâche en tire la place qu'il faut pour la sortie, et
     * l'enregistrement incrémental vérifie que la modification n'a rien fait écrire d'autre. [checkpoint] à chaque
     * objet lu.
     */
    fun revision(document: PDDocument, checkpoint: () -> Unit): Revision
}

/**
 * Ce que le répartiteur dit d'une demande qui modifie un document : ce que la garde en juge, l'outil, et ses plafonds
 * (R-07, R-13). Les gros paramètres d'un outil, que l'appli dépose dans l'espace de travail, le répartiteur les lit
 * avant de le dire : la garde juge ce que l'outil fera.
 */
internal class DocumentWork(
    val request: DocumentRequest,
    val modification: Modification,
    val tool: DocumentTool,
    val limits: ToolLimits,
)

/** Le plan d'une étape `check` : ses termes, et l'empreinte de l'entrée jugée (D-057). */
internal data class JudgedPlan(val terms: PlanTerms, val fingerprint: InputFingerprint)

/**
 * Une étape d'une tâche sur un document (docs/03-ARCHITECTURE.md §5 et §6, R-12, D-056, D-057).
 *
 * `check` copie l'entrée dans l'espace de travail, en calcule l'empreinte, ouvre la copie et la juge : il rend les
 * termes du plan et l'empreinte. Il n'écrit rien d'autre que la copie.
 *
 * `run` rouvre cette copie si elle a encore l'empreinte du plan ; sinon il recopie l'entrée. Il la rejuge, puis, dans
 * cet ordre : un refus ; une entrée ou des termes autres que ceux du plan, `PlanChanged` ; une conséquence que
 * l'utilisateur n'a pas acceptée, `NeedsConsent` ; sinon, l'outil, et l'enregistrement selon la garde, dans `out/`.
 * Aucun chemin n'exécute un outil qui modifie un document sans le rejuger, et rien n'est écrit sur un refus.
 *
 * Les refus de l'ouverture (`PasswordRequired`…) sont des refus ; une entrée qui ne se lit pas, l'échec
 * `InputUnavailable(READ_FAILED)` (§7).
 *
 * Les plafonds de l'outil se lisent par phases (R-13, D-060, décisions 3 et 4), chacune avec tous ses refus (R-11) :
 * la taille de l'entrée avant la copie, seule ; ce que compte la structure de la copie, avant PdfBox ; sa mémoire de
 * travail, pendant et après l'ouverture, seule ; les pages avec les refus de la garde ; enfin la révision, seule, avant
 * la place.
 *
 * La place se mesure deux fois (R-20) : avant la copie, qui ne se fait que si l'entrée tient, sa place réservée ; puis,
 * document jugé, contre la sortie estimée, à `check` après les refus de la garde, à `run` juste avant d'écrire, où elle
 * se libère (caches des autres applis). Les deux disent `NotEnoughSpace`. Un disque qui se remplit malgré tout en cours
 * de route est l'échec `StorageFull` (§7).
 *
 * La progression se compte en millièmes de l'étape, répartis entre ses phases ([StepProgress], R-09, D-060 décision
 * 8) : celle de l'outil n'en est qu'une, tenue à son contrat ([ProgressRule]). Un `Done` donne le total.
 */
internal class DocumentTask(private val work: DocumentWork, private val scope: JobScope) {
    /** Les termes du plan et l'empreinte de l'entrée jugée ; aucune sortie. */
    fun check(): Outcome<JudgedPlan> {
        val progress = StepProgress.ofCheck(scope::progress)
        return readingInput {
            withCopy(freshCopy(progress), progress) { copy ->
                judged(copy, progress) { document, allowed ->
                    val revision = work.tool.revision(document.document, scope::checkpoint)
                    val size = measure(document, allowed, copy, revision)
                    progress.finish(Phase.MEASURE)
                    refusedBySize(size, scope.workspace::missingBytes)
                        ?: Outcome.Done(JudgedPlan(allowed.terms, copy.fingerprint))
                }
            }
        }.completing(progress)
    }

    /**
     * L'outil, si le plan tient : l'entrée de l'empreinte [fingerprint], ses termes refaits égaux à [seen], ses
     * conséquences toutes dans [consented] (D-052). L'accord peut dépasser les termes : ce qu'il porte de plus, la
     * porte le lit.
     */
    fun run(seen: PlanTerms, fingerprint: InputFingerprint, consented: Set<Consequence>): Outcome<Outputs> {
        val progress = StepProgress.ofRun(scope::progress)
        return readingInput {
            // Une sortie restée d'un essai précédent du même plan ne fait pas échouer celui-ci.
            scope.workspace.clearOutputs()
            val kept = InputCopy.reopen(scope.workspace, fingerprint, progress.meter(Phase.REREAD), scope::checkpoint)
            progress.finish(Phase.REREAD)
            withCopy(kept?.let(Copying::Copied) ?: freshCopy(progress), progress) { copy ->
                judged(copy, progress) { document, allowed ->
                    val missing = allowed.terms.consequences - consented
                    when {
                        copy.fingerprint != fingerprint || allowed.terms != seen ->
                            Outcome.Refused(listOf(Refusal.PlanChanged))
                        missing.isNotEmpty() -> Outcome.Refused(listOf(Refusal.NeedsConsent(missing)))
                        else -> {
                            val revision = work.tool.revision(document.document, scope::checkpoint)
                            val size = measure(document, allowed, copy, revision)
                            progress.finish(Phase.MEASURE)
                            refusedBySize(size, scope.workspace::makeRoom)
                                ?: Outcome.Done(save(document, allowed, revision, size, progress))
                        }
                    }
                }
            }
        }.completing(progress)
    }

    /**
     * La copie de l'entrée, faite à cet instant. L'espace de travail d'abord : sans lui, l'appli n'a pas à ouvrir le
     * fichier, peut-être à le télécharger. Le descripteur de l'entrée est fermé dès la copie faite.
     */
    private fun freshCopy(progress: StepProgress): Copying {
        val workspace = scope.workspace
        return scope.openInput(work.request.input).use { input ->
            InputCopy.copy(input, workspace, work.limits, progress.meter(Phase.COPY), scope::checkpoint)
        }
    }

    /**
     * [then] sur la copie, faite ou gardée, fermée au retour quoi qu'il arrive ; si la taille de l'entrée dépasse son
     * plafond, ou si la place manque pour la copier, ce refus seul : rien n'a été jugé (D-057, D-060).
     */
    private inline fun <T> withCopy(copying: Copying, progress: StepProgress, then: (CopiedInput) -> Outcome<T>): Outcome<T> =
        when (copying) {
            is Copying.TooLarge -> Outcome.Refused(copying.reasons)
            is Copying.NoRoom -> Outcome.Refused(listOf(Refusal.NotEnoughSpace(copying.missingBytes)))
            is Copying.Copied -> copying.input.use { copy ->
                progress.finish(Phase.COPY)
                then(copy)
            }
        }

    /**
     * Ce qu'écrira au plus l'enregistrement de [opened], qui fera [revision] (R-20). Il se mesure document ouvert : la
     * copie et le débordement de PdfBox occupent déjà leur place, à `check` comme à `run`, qui refait la même
     * ouverture ; le débordement, plafonné à la place allouable (D-059), n'a pas entamé la réserve d'Android, que la
     * mesure ne voit pas.
     */
    private fun measure(opened: OpenedDocument, allowed: Verdict.Allowed, copy: CopiedInput, revision: Revision) =
        SavePlan.measure(opened, allowed.mode, copy.fingerprint.size, revision, scope::checkpoint)

    /**
     * Ce que la taille de l'enregistrement fait refuser : une révision plus grande que son plafond, seule, car libérer
     * de la place n'y changerait rien (D-060, décision 3) ; sinon la place qui manque encore après [room], qui la
     * mesure (`check`) ou la fait (`run`, R-20). Nul si tout tient.
     */
    private inline fun refusedBySize(size: SaveSize, room: (Long) -> Long): Outcome.Refused? {
        work.limits.revisionBytes.refusal(size.revisionBytes)?.let { return Outcome.Refused(listOf(it)) }
        val missing = room(size.outputBytes)
        return if (missing > 0) Outcome.Refused(listOf(Refusal.NotEnoughSpace(missing))) else null
    }

    /**
     * Juge [copy] : les plafonds d'avant PdfBox (D-060, décisions 3 et 4), rejugés sur une copie gardée depuis `check`
     * comme sur une neuve ; puis son ouverture avec le mot de passe de la demande (R-14), au plus le plafond de sa
     * mémoire de travail ; et, s'il n'est pas refusé, [then]. Une mémoire de travail qui dépasse son plafond, à
     * l'ouverture ou après, en est le seul refus : la sortie d'un `run`, jamais nommée, est effacée.
     */
    private fun <T> judged(
        copy: CopiedInput,
        progress: StepProgress,
        then: (OpenedDocument, Verdict.Allowed) -> Outcome<T>,
    ): Outcome<T> {
        val bytes = ChannelBytes(copy.channel, ChannelReads(), scope::checkpoint)
        val working = when (val admission = work.limits.admission(bytes, scope::checkpoint)) {
            is Admission.Refused -> return Outcome.Refused(admission.reasons)
            is Admission.Admitted -> admission.working
        }
        return try {
            opened(copy, working, progress, then)
        } catch (exceeded: TooLargeException) {
            Outcome.Refused(listOf(exceeded.exceeded))
        }
    }

    /**
     * [copy] admis, ouvert avec au plus [working] de mémoire de travail, jugé par la garde, ses pages au-delà de leur
     * plafond refusées avec ce qu'elle refuse (R-11) ; puis [then]. Tout ce qui suit l'ouverture relève ce que PdfBox a
     * avalé ([OpenedDocument.checked]) ; le document est fermé au retour.
     */
    private fun <T> opened(
        copy: CopiedInput,
        working: Limit,
        progress: StepProgress,
        then: (OpenedDocument, Verdict.Allowed) -> Outcome<T>,
    ): Outcome<T> {
        val memory = scope.workspace.memory(working)
        val document = when (val opening = DocumentOpener.open(copy.channel, work.request.password, memory, scope::checkpoint)) {
            is Opening.Refused -> return Outcome.Refused(listOf(opening.reason))
            is Opening.Opened -> opening.document
        }
        progress.finish(Phase.OPEN)
        return document.use {
            document.checked {
                val guarded = Guard.judge(document.facts, work.modification)
                when (val verdict = work.limits.withPages(guarded, document.facts.pages)) {
                    is Verdict.Refused -> Outcome.Refused(verdict.reasons)
                    is Verdict.Allowed -> then(document, verdict)
                }
            }
        }
    }

    /**
     * La modification de l'outil, qui a annoncé [revision], enregistrée selon la garde dans la sortie de l'étape, en au
     * plus les octets de [size].
     */
    private fun save(
        document: OpenedDocument,
        allowed: Verdict.Allowed,
        revision: Revision,
        size: SaveSize,
        progress: StepProgress,
    ): Outputs = scope.workspace.newOutput(OUTPUT, size.outputBytes, scope::checkpoint).use { output ->
        val edit = Edit(revision) { pdf -> work.tool.modify(pdf, ToolScope(progress)) }
        SavePlan.save(document, allowed, edit, output.stream, Saving(progress, size))
        Outputs(listOf(output.commit()))
    }

    /**
     * Ce que l'outil reçoit pendant sa modification (D-057) : sa progression, tenue au contrat de [ProgressRule], est
     * rapportée à la phase de la modification. Un total nul la donne entière.
     */
    private inner class ToolScope(private val progress: StepProgress) : ModifyScope {
        private val rule = ProgressRule()

        override fun checkpoint() = scope.checkpoint()

        override fun progress(done: Int, total: Int) {
            if (rule.admit(done, total)) progress.advance(Phase.MODIFY, done.toLong(), total.toLong())
        }
    }

    /**
     * Ce que l'enregistrement reçoit de l'étape : son annulation, et son avancée rapportée aux phases de l'étape,
     * l'écriture sur [size].
     */
    private inner class Saving(private val progress: StepProgress, private val size: SaveSize) : SaveScope {
        override fun checkpoint() = scope.checkpoint()

        override fun fingerprinted() = progress.finish(Phase.BEFORE)

        override fun compared() = progress.finish(Phase.AFTER)

        override fun written(units: Long) = progress.advance(Phase.WRITE, units, size.writeUnits)
    }

    /**
     * [step], où une entrée qui ne se lit pas est l'échec `InputUnavailable(READ_FAILED)`, jamais un refus. Sa cause
     * ne passe pas : elle peut porter le chemin du fichier (R-25).
     */
    private inline fun <T> readingInput(step: () -> Outcome<T>): Outcome<T> = try {
        step()
    } catch (expected: InputReadException) {
        Outcome.Failed(Failure.InputUnavailable(work.request.input, InputProblem.READ_FAILED))
    }

    private companion object {
        /** La sortie d'un outil sur un document : le document modifié, que la porte nomme pour l'utilisateur. */
        val OUTPUT = OutputFile("document.pdf", OutputKind.PDF)
    }
}

/** Un `Done` donne le total de l'étape (R-09) ; un refus ou un échec n'y ajoute rien. */
private fun <T> Outcome<T>.completing(progress: StepProgress): Outcome<T> =
    also { if (it is Outcome.Done) progress.complete() }
