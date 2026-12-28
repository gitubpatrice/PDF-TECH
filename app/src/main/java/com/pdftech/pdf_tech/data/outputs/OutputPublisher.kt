package com.pdftech.pdf_tech.data.outputs

import android.net.Uri
import android.os.CancellationSignal
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.core.cancelling
import com.pdftech.pdf_tech.core.loadOrFailure
import com.pdftech.pdf_tech.data.files.PDF_TYPE
import com.pdftech.pdf_tech.engine.contract.FileFingerprint
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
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
 * [targetOf] ouvre une destination, [reread] y relit ce qui est publié, [fileOf] trouve une sortie dans son espace : de
 * vrais fichiers, ou ceux d'un test.
 */
class OutputPublisher internal constructor(
    private val gate: StartupGate,
    private val io: CoroutineDispatcher,
    private val targetOf: (destination: Destination, count: Int, cancellation: CancellationSignal) -> PublishTarget,
    private val reread: (Uri) -> FileFingerprint,
    private val fileOf: (WorkspaceRef, OutputFile) -> File,
) {
    suspend fun publish(workspace: WorkspaceRef, outputs: List<NamedOutput>, destination: Destination): PublishResult {
        val files = outputs.map { (output, name) -> PrivateFile(fileOf(workspace, output), name, mimeTypeOf(output.kind)) }
        return publish(files, destination, isLast = false)
    }

    /** Le contenu d'avant d'un document en suspens ; seuls des PDF se remplacent aujourd'hui. */
    suspend fun publish(copy: RescuedCopy, destination: Destination): PublishResult =
        publish(listOf(PrivateFile(copy.file, copy.name, mimeTypeOf(OutputKind.PDF))), destination, isLast = false)

    /** Publie [files] avant que leurs originaux s'effacent : chacun est relu là où il est publié, et doit être le même. */
    suspend fun publishForGood(files: List<PrivateFile>, destination: Destination): PublishResult =
        publish(files, destination, isLast = true)

    /** [isLast] : les originaux [sources] ne survivront pas à cette publication. */
    private suspend fun publish(sources: List<PrivateFile>, destination: Destination, isLast: Boolean): PublishResult {
        require(sources.isNotEmpty()) { "rien à publier" }
        require(sources.size == 1 || destination !is Destination.ChosenDocument) { "plusieurs sorties pour un seul document" }
        gate.await()
        val caller = currentCoroutineContext()
        return cancelling { cancellation ->
            withContext(NonCancellable) {
                withContext(io) {
                    loadOrFailure { targetOf(destination, sources.size, cancellation) }.fold(
                        onSuccess = { target -> target.use { publishTo(it, sources, isLast, caller) } },
                        onFailure = { failure ->
                            caller.ensureActive()
                            PublishResult.NotPublished(problemOf(failure), left = emptyList())
                        },
                    )
                }
            }
        }
    }

    /** Publie dans [target], tant que la coroutine de [caller] n'est pas annulée. */
    private suspend fun publishTo(
        target: PublishTarget,
        sources: List<PrivateFile>,
        isLast: Boolean,
        caller: CoroutineContext,
    ): PublishResult {
        val drafts = mutableListOf<Draft>()
        val attempt = loadOrFailure {
            for ((file, name, mimeType) in sources) {
                caller.ensureActive()
                val draft = target.create(name, mimeType)
                drafts += draft
                draft.write(file)
            }
            drafts.zip(sources) { draft, source ->
                caller.ensureActive()
                draft.finish().also { if (isLast) check(it, source) }
            }
        }
        return attempt.fold(PublishResult::Published) { failure ->
            val left = withdraw(drafts)
            if (left.isEmpty()) caller.ensureActive()
            PublishResult.NotPublished(problemOf(failure), left, unrestored = target.replaces && left.isNotEmpty())
        }
    }

    private fun check(published: PublishedFile, source: PrivateFile) {
        if (reread(published.uri) != source.file.fingerprint()) throw IOException("relecture différente")
    }

    /** Retire [drafts], et nomme ceux qui restent. */
    private suspend fun withdraw(drafts: List<Draft>): List<String> =
        drafts.filterNot { draft -> loadOrFailure { draft.remove() }.getOrDefault(false) }.map(Draft::name)

    private fun mimeTypeOf(kind: OutputKind): String = when (kind) {
        OutputKind.PDF -> PDF_TYPE
        OutputKind.IMAGE -> "image/jpeg"
        OutputKind.TEXT -> "text/plain"
    }
}
