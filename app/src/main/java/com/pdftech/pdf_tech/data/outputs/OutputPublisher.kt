package com.pdftech.pdf_tech.data.outputs

import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.core.loadOrFailure
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.CoroutineContext

/**
 * La porte de publication (R-18, docs/03-ARCHITECTURE.md §6 ; D-063, D) : la seule à écrire là où l'utilisateur voit.
 *
 * Tout ou rien, au mieux : elle écrit d'abord toutes les sorties sous une forme invisible, ou vide, puis les nomme une à
 * une. Un échec pendant l'écriture, le cas courant, ne laisse donc rien voir ; un échec pendant le nommage retire ce qui
 * l'était déjà. Annulée, elle retire de même ce qu'elle a créé avant de laisser passer l'annulation.
 *
 * L'annulation se lit entre deux gestes, elle ne coupe pas la coroutine : arrivée après le dernier, elle ferait perdre le
 * résultat d'une publication finie, et l'écran dirait « annulé » d'un fichier bien là. La porte rend alors `Published`.
 *
 * [targetOf] ouvre une destination, [fileOf] trouve une sortie dans son espace : de vrais fichiers, ou ceux d'un test.
 */
class OutputPublisher internal constructor(
    private val gate: StartupGate,
    private val io: CoroutineDispatcher,
    private val targetOf: (destination: Destination, count: Int) -> PublishTarget,
    private val fileOf: (WorkspaceRef, OutputFile) -> File,
) {
    suspend fun publish(workspace: WorkspaceRef, outputs: List<NamedOutput>, destination: Destination): PublishResult {
        require(outputs.isNotEmpty()) { "rien à publier" }
        require(outputs.size == 1 || destination !is Destination.ChosenDocument) { "plusieurs sorties pour un seul document" }
        gate.await()
        val caller = currentCoroutineContext()
        return withContext(NonCancellable) {
            withContext(io) {
                loadOrFailure { targetOf(destination, outputs.size) }.fold(
                    onSuccess = { target -> target.use { publishTo(it, workspace, outputs, caller) } },
                    onFailure = { PublishResult.NotPublished(problemOf(it), left = emptyList()) },
                )
            }
        }
    }

    /** Publie dans [target], tant que la coroutine de [caller] n'est pas annulée. */
    private suspend fun publishTo(
        target: PublishTarget,
        workspace: WorkspaceRef,
        outputs: List<NamedOutput>,
        caller: CoroutineContext,
    ): PublishResult {
        val drafts = mutableListOf<Draft>()
        val attempt = loadOrFailure {
            for ((output, name) in outputs) {
                caller.ensureActive()
                val draft = target.create(name, mimeTypeOf(output.kind))
                drafts += draft
                draft.write(fileOf(workspace, output)) { caller.ensureActive() }
            }
            drafts.map { draft ->
                caller.ensureActive()
                draft.finish()
            }
        }
        return attempt.fold(PublishResult::Published) { failure ->
            val left = withdraw(drafts)
            caller.ensureActive()
            PublishResult.NotPublished(problemOf(failure), left)
        }
    }

    /** Retire [drafts], et nomme ceux qui restent. */
    private suspend fun withdraw(drafts: List<Draft>): List<String> =
        drafts.filterNot { draft -> loadOrFailure { draft.remove() }.getOrDefault(false) }.map(Draft::name)

    private fun mimeTypeOf(kind: OutputKind): String = when (kind) {
        OutputKind.PDF -> "application/pdf"
        OutputKind.IMAGE -> "image/jpeg"
        OutputKind.TEXT -> "text/plain"
    }
}
