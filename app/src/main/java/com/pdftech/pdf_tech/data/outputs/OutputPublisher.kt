package com.pdftech.pdf_tech.data.outputs

import android.os.CancellationSignal
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.core.loadOrFailure
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
 * De même s'il reste quelque chose à dire : ce qui n'a pas pu se retirer, ou se remettre. Pendant un geste, elle passe par
 * le signal que [targetOf] reçoit : un fournisseur en ligne peut faire attendre des minutes.
 *
 * [targetOf] ouvre une destination, [fileOf] trouve une sortie dans son espace : de vrais fichiers, ou ceux d'un test.
 */
class OutputPublisher internal constructor(
    private val gate: StartupGate,
    private val io: CoroutineDispatcher,
    private val targetOf: (destination: Destination, count: Int, cancellation: CancellationSignal) -> PublishTarget,
    private val fileOf: (WorkspaceRef, OutputFile) -> File,
) {
    suspend fun publish(workspace: WorkspaceRef, outputs: List<NamedOutput>, destination: Destination): PublishResult =
        publish(outputs.map { (output, name) -> Source(fileOf(workspace, output), name, mimeTypeOf(output.kind)) }, destination)

    /** Le contenu d'avant d'un document en suspens ; seuls des PDF se remplacent aujourd'hui. */
    suspend fun publish(copy: RescuedCopy, destination: Destination): PublishResult =
        publish(listOf(Source(copy.file, copy.name, mimeTypeOf(OutputKind.PDF))), destination)

    private suspend fun publish(sources: List<Source>, destination: Destination): PublishResult {
        require(sources.isNotEmpty()) { "rien à publier" }
        require(sources.size == 1 || destination !is Destination.ChosenDocument) { "plusieurs sorties pour un seul document" }
        gate.await()
        val caller = currentCoroutineContext()
        return cancelling(caller) { cancellation ->
            withContext(NonCancellable) {
                withContext(io) {
                    loadOrFailure { targetOf(destination, sources.size, cancellation) }.fold(
                        onSuccess = { target -> target.use { publishTo(it, sources, caller) } },
                        onFailure = { failure ->
                            caller.ensureActive()
                            PublishResult.NotPublished(problemOf(failure), left = emptyList())
                        },
                    )
                }
            }
        }
    }

    /**
     * [work], avec un signal qui s'annule avec la coroutine de [caller], à l'instant même et d'où qu'elle s'annule. Le travail
     * fini, il ne s'annule plus : un fournisseur finit parfois d'envoyer après avoir tout reçu.
     */
    private suspend fun <T> cancelling(caller: CoroutineContext, work: suspend (CancellationSignal) -> T): T {
        val signal = CancellationSignal()
        val relay = CoroutineScope(caller).launch(Dispatchers.Unconfined) {
            try {
                awaitCancellation()
            } finally {
                if (!caller.isActive) signal.cancel()
            }
        }
        return try {
            work(signal)
        } finally {
            relay.cancel()
        }
    }

    /** Publie dans [target], tant que la coroutine de [caller] n'est pas annulée. */
    private suspend fun publishTo(target: PublishTarget, sources: List<Source>, caller: CoroutineContext): PublishResult {
        val drafts = mutableListOf<Draft>()
        val attempt = loadOrFailure {
            for ((file, name, mimeType) in sources) {
                caller.ensureActive()
                val draft = target.create(name, mimeType)
                drafts += draft
                draft.write(file)
            }
            drafts.map { draft ->
                caller.ensureActive()
                draft.finish()
            }
        }
        return attempt.fold(PublishResult::Published) { failure ->
            val left = withdraw(drafts)
            if (left.isEmpty()) caller.ensureActive()
            PublishResult.NotPublished(problemOf(failure), left, unrestored = target.replaces && left.isNotEmpty())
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

    /** Un fichier à publier sous [name]. */
    private data class Source(val file: File, val name: String, val mimeType: String)
}
