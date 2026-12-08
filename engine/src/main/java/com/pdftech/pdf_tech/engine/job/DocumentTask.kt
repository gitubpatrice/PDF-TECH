package com.pdftech.pdf_tech.engine.job

import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.DocumentRequest
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.ToolValue
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.Guard
import com.pdftech.pdf_tech.engine.document.InputReadException
import com.pdftech.pdf_tech.engine.document.Modification
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.Opening
import com.pdftech.pdf_tech.engine.document.SaveMode
import com.pdftech.pdf_tech.engine.document.Verdict

/**
 * Un outil qui modifie un document : il reçoit le document ouvert et jugé, et le mode d'enregistrement que la garde a
 * choisi, qu'il exécute sans le redécider (D-049, D-056).
 */
internal fun interface DocumentTool<out V : ToolValue> {
    fun run(document: OpenedDocument, mode: SaveMode, scope: JobScope): Outcome<V>
}

/** Ce que le répartiteur dit d'une demande qui modifie un document : ce que la garde en juge, et l'outil (R-07). */
internal class DocumentWork<out V : ToolValue>(
    val request: DocumentRequest<V>,
    val modification: Modification,
    val tool: DocumentTool<V>,
)

/**
 * Une étape d'une tâche sur un document (docs/03-ARCHITECTURE.md §5, R-12, D-056) : elle ouvre le document une fois,
 * lit ses faits et le juge. À `check`, elle rend les termes du plan ; à `run`, elle le rejuge sur le fichier tel qu'il
 * est alors, puis, dans cet ordre : un refus ; des termes différents de ceux que l'utilisateur a vus, `PlanChanged` ;
 * une conséquence qu'il n'a pas acceptée, `NeedsConsent` ; sinon, l'outil. Aucun chemin n'exécute un outil qui modifie
 * un document sans le rejuger, et rien n'est écrit sur un refus.
 *
 * Les refus de l'ouverture (`PasswordRequired`…) sont des refus ; un descripteur qui ne se lit pas, l'échec
 * `InputUnavailable(READ_FAILED)` (§7).
 */
internal class DocumentTask<out V : ToolValue>(private val work: DocumentWork<V>, private val scope: JobScope) {
    /** Les termes du plan ; aucune sortie. */
    fun check(): Outcome<PlanTerms> = judged { _, allowed -> Outcome.Done(allowed.terms) }

    /**
     * L'outil, si le plan tient : ses termes refaits égaux à [seen], ses conséquences toutes dans [consented] (D-052).
     * L'accord peut dépasser les termes : ce qu'il porte de plus, la porte le lit.
     */
    fun run(seen: PlanTerms, consented: Set<Consequence>): Outcome<V> = judged { document, allowed ->
        val missing = allowed.terms.consequences - consented
        when {
            allowed.terms != seen -> Outcome.Refused(listOf(Refusal.PlanChanged))
            missing.isNotEmpty() -> Outcome.Refused(listOf(Refusal.NeedsConsent(missing)))
            else -> work.tool.run(document, allowed.mode, scope)
        }
    }

    /** Ouvre le document, le juge, et, s'il n'est pas refusé, le donne à [then] ; il est fermé au retour. */
    private fun <T> judged(then: (OpenedDocument, Verdict.Allowed) -> Outcome<T>): Outcome<T> = try {
        when (val opening = open()) {
            is Opening.Refused -> Outcome.Refused(listOf(opening.reason))
            is Opening.Opened -> opening.document.use { document -> judge(document, then) }
        }
    } catch (expected: InputReadException) {
        Outcome.Failed(Failure.InputUnavailable(work.request.input, InputProblem.READ_FAILED))
    }

    private fun <T> judge(document: OpenedDocument, then: (OpenedDocument, Verdict.Allowed) -> Outcome<T>): Outcome<T> =
        when (val verdict = Guard.judge(document.facts, work.modification)) {
            is Verdict.Refused -> Outcome.Refused(verdict.reasons)
            is Verdict.Allowed -> then(document, verdict)
        }

    /**
     * L'entrée de la demande, que l'appli ouvre à cet instant, ouverte avec le mot de passe de la demande (R-14).
     * L'espace de travail d'abord : sans lui, l'appli n'a pas à ouvrir le fichier, peut-être à le télécharger.
     */
    private fun open(): Opening {
        val memory = scope.workspace.memory
        val request = work.request
        val channel = ParcelFileDescriptor.AutoCloseInputStream(scope.openInput(request.input)).channel
        return DocumentOpener.open(channel, request.password, memory, scope::checkpoint)
    }
}
