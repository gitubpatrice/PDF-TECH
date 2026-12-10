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
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.Guard
import com.pdftech.pdf_tech.engine.document.InputReadException
import com.pdftech.pdf_tech.engine.document.Modification
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.Opening
import com.pdftech.pdf_tech.engine.document.Verdict
import com.pdftech.pdf_tech.engine.write.Edit
import com.pdftech.pdf_tech.engine.write.Revision
import com.pdftech.pdf_tech.engine.write.SavePlan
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
 * Ce que le répartiteur dit d'une demande qui modifie un document : ce que la garde en juge, et l'outil (R-07). Les gros
 * paramètres d'un outil, que l'appli dépose dans l'espace de travail, le répartiteur les lit avant de le dire : la garde
 * juge ce que l'outil fera.
 */
internal class DocumentWork(
    val request: DocumentRequest,
    val modification: Modification,
    val tool: DocumentTool,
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
 * La place se mesure deux fois (R-20) : avant la copie, qui ne se fait que si l'entrée tient, sa place réservée ; puis,
 * document jugé, contre la sortie estimée, à `check` après les refus de la garde, à `run` juste avant d'écrire, où elle
 * se libère (caches des autres applis). Les deux disent `NotEnoughSpace`. Un disque qui se remplit malgré tout en cours
 * de route est l'échec `StorageFull` (§7).
 */
internal class DocumentTask(private val work: DocumentWork, private val scope: JobScope) {
    private val modifyScope = object : ModifyScope {
        override fun checkpoint() = scope.checkpoint()

        override fun progress(done: Int, total: Int) = scope.progress(done, total)
    }

    /** Les termes du plan et l'empreinte de l'entrée jugée ; aucune sortie. */
    fun check(): Outcome<JudgedPlan> = readingInput {
        withCopy(freshCopy()) { copy ->
            judged(copy) { document, allowed ->
                val revision = work.tool.revision(document.document, scope::checkpoint)
                val missing = scope.workspace.missingBytes(outputBytes(document, allowed, copy, revision))
                notEnoughSpace(missing) ?: Outcome.Done(JudgedPlan(allowed.terms, copy.fingerprint))
            }
        }
    }

    /**
     * L'outil, si le plan tient : l'entrée de l'empreinte [fingerprint], ses termes refaits égaux à [seen], ses
     * conséquences toutes dans [consented] (D-052). L'accord peut dépasser les termes : ce qu'il porte de plus, la
     * porte le lit.
     */
    fun run(seen: PlanTerms, fingerprint: InputFingerprint, consented: Set<Consequence>): Outcome<Outputs> =
        readingInput {
            // Une sortie restée d'un essai précédent du même plan ne fait pas échouer celui-ci.
            scope.workspace.clearOutputs()
            val kept = InputCopy.reopen(scope.workspace, fingerprint, scope::checkpoint)
            withCopy(kept?.let(Copying::Copied) ?: freshCopy()) { copy ->
                judged(copy) { document, allowed ->
                    val missing = allowed.terms.consequences - consented
                    when {
                        copy.fingerprint != fingerprint || allowed.terms != seen ->
                            Outcome.Refused(listOf(Refusal.PlanChanged))
                        missing.isNotEmpty() -> Outcome.Refused(listOf(Refusal.NeedsConsent(missing)))
                        else -> {
                            val revision = work.tool.revision(document.document, scope::checkpoint)
                            val bytes = outputBytes(document, allowed, copy, revision)
                            val lacking = scope.workspace.makeRoom(bytes)
                            notEnoughSpace(lacking) ?: Outcome.Done(save(document, allowed, revision, bytes))
                        }
                    }
                }
            }
        }

    /**
     * La copie de l'entrée, faite à cet instant. L'espace de travail d'abord : sans lui, l'appli n'a pas à ouvrir le
     * fichier, peut-être à le télécharger. Le descripteur de l'entrée est fermé dès la copie faite.
     */
    private fun freshCopy(): Copying {
        val workspace = scope.workspace
        return scope.openInput(work.request.input).use { input -> InputCopy.copy(input, workspace, scope::checkpoint) }
    }

    /** [then] sur la copie ; si la place manque pour la faire, ce refus seul : rien n'a été lu (D-057). */
    private inline fun <T> withCopy(copying: Copying, then: (CopiedInput) -> Outcome<T>): Outcome<T> = when (copying) {
        is Copying.NoRoom -> Outcome.Refused(listOf(Refusal.NotEnoughSpace(copying.missingBytes)))
        is Copying.Copied -> then(copying.input)
    }

    /**
     * Ce qu'écrira au plus l'enregistrement de [opened], qui fera [revision] (R-20). Il se mesure document ouvert : la
     * copie et le débordement de PdfBox occupent déjà leur place, à `check` comme à `run`, qui refait la même
     * ouverture ; le débordement, plafonné à la place allouable (D-059), n'a pas entamé la réserve d'Android, que la
     * mesure ne voit pas.
     */
    private fun outputBytes(opened: OpenedDocument, allowed: Verdict.Allowed, copy: CopiedInput, revision: Revision) =
        SavePlan.outputBytes(opened, allowed.mode, copy.fingerprint.size, revision, scope::checkpoint)

    /** `NotEnoughSpace` s'il manque [missingBytes] octets ; nul s'il n'en manque aucun. */
    private fun notEnoughSpace(missingBytes: Long): Outcome.Refused? =
        if (missingBytes > 0) Outcome.Refused(listOf(Refusal.NotEnoughSpace(missingBytes))) else null

    /**
     * Ouvre [copy] avec le mot de passe de la demande (R-14), le juge, et, s'il n'est pas refusé, le donne à [then] ;
     * il est fermé au retour.
     */
    private fun <T> judged(copy: CopiedInput, then: (OpenedDocument, Verdict.Allowed) -> Outcome<T>): Outcome<T> {
        val memory = scope.workspace.memory()
        val opening = DocumentOpener.open(copy.channel, work.request.password, memory, scope::checkpoint)
        return when (opening) {
            is Opening.Refused -> Outcome.Refused(listOf(opening.reason))
            is Opening.Opened -> opening.document.use { document ->
                when (val verdict = Guard.judge(document.facts, work.modification)) {
                    is Verdict.Refused -> Outcome.Refused(verdict.reasons)
                    is Verdict.Allowed -> then(document, verdict)
                }
            }
        }
    }

    /**
     * La modification de l'outil, qui a annoncé [revision], enregistrée selon la garde dans la sortie de l'étape, en au
     * plus [bytes] octets.
     */
    private fun save(document: OpenedDocument, allowed: Verdict.Allowed, revision: Revision, bytes: Long): Outputs =
        scope.workspace.newOutput(OUTPUT, bytes).use { output ->
            val edit = Edit(revision) { pdf -> work.tool.modify(pdf, modifyScope) }
            SavePlan.save(document, allowed, edit, output.stream, scope::checkpoint)
            Outputs(listOf(output.commit()))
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
