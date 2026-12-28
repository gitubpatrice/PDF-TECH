package com.pdftech.pdf_tech.data.outputs

import android.content.Context
import android.net.Uri
import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.loadOrFailure
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Un document dont le remplacement ne s'est pas fini, et dont l'appli garde le contenu d'avant. [name] est nul si son
 * journal ne se lit plus : on ne sait plus alors où le remettre.
 */
data class SuspendedReplacement(val id: String, val name: String?)

/** Le contenu d'avant d'un document en suspens, à enregistrer ailleurs. */
class RescuedCopy internal constructor(internal val file: File, internal val name: String)

/** Ce qu'une vie précédente de l'appli a laissé de ses remplacements, relevé avant que celle-ci n'en commence. */
class ReplacementLeftovers internal constructor(
    internal val replacements: List<Replacement>,
    internal val strayCopies: List<File>,
)

/**
 * La suite d'un remplacement interrompu (R-19 ; D-063, E5 et E8), en deux temps comme [InterruptedPublications].
 *
 * L'original ne se remet d'office que s'il est vide : tout autre contenu peut être notre écriture coupée, mais aussi un
 * travail fait depuis, la reprise n'ayant lieu qu'au lancement suivant. L'accueil le demande alors à l'utilisateur, et la
 * copie ne part qu'avec sa réponse. D'ici là, l'appli tient le document : rien ne le remplace de nouveau.
 */
@Singleton
class InterruptedReplacements internal constructor(
    private val context: Context,
    private val io: CoroutineDispatcher,
    private val claims: DocumentClaims,
    private val documents: ChosenDocuments,
) {
    private val folder = PublishTargets.recoveryFolder(context)
    private val found = MutableStateFlow(emptyList<SuspendedReplacement>())

    @Inject
    constructor(@ApplicationContext context: Context, @IoDispatcher io: CoroutineDispatcher, claims: DocumentClaims) :
        this(context, io, claims, ChosenDocuments(context))

    /** Ceux qui attendent une réponse. */
    val suspended: StateFlow<List<SuspendedReplacement>> = found.asStateFlow()

    suspend fun survey(): ReplacementLeftovers = withContext(io) {
        val replacements = Replacement.allIn(folder)
        replacements.mapNotNull { it.story()?.document }.forEach { document ->
            claims.take(document)
            claims.access.hold(document)
        }
        ReplacementLeftovers(replacements, Replacement.strayCopiesIn(folder))
    }

    suspend fun settle(leftovers: ReplacementLeftovers) = withContext(io) {
        leftovers.strayCopies.forEach(File::delete)
        leftovers.replacements.forEach { if (isOver(it)) close(it) else ask(it) }
    }

    /** Montre [replacement] à l'accueil : son original n'est pas remis. */
    internal fun ask(replacement: Replacement) =
        found.update { it + SuspendedReplacement(replacement.id, replacement.story()?.name) }

    /** Remet le document [id] comme il était ; faux si ce n'est pas possible, et rien n'est oublié. */
    suspend fun restore(id: String): Boolean = toTheEnd {
        val replacement = Replacement.of(folder, id)
        loadOrFailure { replacement.restore(documents) }.onSuccess { close(replacement) }.isSuccess
    }

    /** La copie de secours du document [id], à publier ; [forgetOnceIn] ensuite. */
    fun copy(id: String): RescuedCopy = RescuedCopy(
        file = Replacement.of(folder, id).copy,
        name = found.value.firstOrNull { it.id == id }?.name.orEmpty(),
    )

    /**
     * La copie du document [id] vient d'être enregistrée dans [destination]. Elle ne s'oublie que relue, chez un fournisseur
     * de l'appareil ; faux sinon : « remis » à un autre ne prouve pas qu'elle y soit, et c'est peut-être la seule.
     */
    suspend fun forgetOnceIn(destination: Uri, id: String): Boolean {
        if (!documents.isLocal(destination)) return false
        delete(id)
        return true
    }

    /** L'utilisateur n'a plus besoin de la copie du document [id]. */
    suspend fun delete(id: String) = toTheEnd { close(Replacement.of(folder, id)) }

    /** Vrai si le document est dans un état connu : le nouveau, l'ancien, ou l'ancien remis parce qu'il était vide. */
    private suspend fun isOver(replacement: Replacement): Boolean = loadOrFailure {
        val story = replacement.story()
        when {
            story == null -> !replacement.isPrepared()
            !story.isTouched -> true
            else -> {
                val now = documents.fingerprintOf(story.document)
                if (now.size == 0L) replacement.restore(documents)
                now.size == 0L || now == story.output || now == story.original
            }
        }
    }.getOrDefault(false)

    private fun close(replacement: Replacement) {
        val document = replacement.story()?.document
        replacement.forget()
        document?.let {
            claims.release(it)
            claims.access.letGo(it)
        }
        found.update { all -> all.filterNot { it.id == replacement.id } }
    }

    /** L'écran quitté ou non : une remise coupée laisserait le document à moitié écrit. */
    private suspend fun <T> toTheEnd(work: suspend () -> T): T = withContext(NonCancellable) { withContext(io) { work() } }
}
