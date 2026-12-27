package com.pdftech.pdf_tech.data.outputs

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.loadOrFailure
import com.pdftech.pdf_tech.data.outputs.ChosenDocuments.Content
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Une publication que la mort de l'appli a coupée, et qui a laissé quelque chose : [published] sorties finies sur
 * [expected], et les documents [incomplete], peut-être tronqués. L'accueil la montre jusqu'à ce que l'utilisateur l'ait lue.
 */
data class InterruptedPublication(val id: String, val expected: Int, val published: Int, val incomplete: List<String>)

/** Ce qu'une vie précédente de l'appli a laissé en route, relevé avant que celle-ci ne publie. */
class Leftovers internal constructor(
    internal val pendingRows: List<Uri>,
    internal val workingFiles: List<File>,
    internal val journals: List<File>,
)

/**
 * La suite d'une publication interrompue (R-19 ; D-063, B4 et D4), en deux temps : [survey], devant la barrière du
 * démarrage, ne fait que relever, en local ; [settle], derrière elle, retire, et parle à des fournisseurs peut-être lents.
 *
 * Seul ce qui n'a rien à perdre se retire : une ligne en attente, un fichier de travail, un document vide. Un document à
 * moitié écrit n'est pas supprimé : l'utilisateur a pu, depuis, y mettre autre chose. Une sortie finie reste : il l'a
 * peut-être déjà reprise.
 */
@Singleton
class InterruptedPublications @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    private val claims: DocumentClaims,
) {
    private val resolver: ContentResolver = context.contentResolver
    private val documents = ChosenDocuments(context)
    private val folder = PublishTargets.recoveryFolder(context)
    private val found = MutableStateFlow(emptyList<InterruptedPublication>())

    val publications: StateFlow<List<InterruptedPublication>> = found.asStateFlow()

    suspend fun survey(): Leftovers = withContext(io) {
        val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val journals = PublicationJournal.filesIn(folder)
        // Tenus jusqu'à ce qu'ils soient réglés : une publication d'ici pourrait sinon y écrire, et la suite l'effacer.
        journals.forEach { journal -> PublicationJournal.read(journal)?.chosen?.let(claims::take) }
        Leftovers(
            pendingRows = if (modern) MediaStoreTarget.pendingRows(resolver, context.packageName) else emptyList(),
            workingFiles = if (modern) emptyList() else SharedFolderTarget.workingFiles(PublishTargets.sharedFolder()),
            journals = journals,
        )
    }

    /** Rend les permissions qu'aucune reprise ne demande : après tous les relevés, et avant que rien d'autre ne commence. */
    suspend fun giveBackForgottenPermissions() = withContext(io) { DocumentLease.giveBackForgotten(resolver, claims) }

    /** Chacun à part : un fournisseur qui refuse, ou qui n'est plus là, n'empêche pas les autres. */
    suspend fun settle(leftovers: Leftovers) = withContext(io) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            leftovers.pendingRows.forEach { row -> loadOrFailure { MediaStoreTarget.remove(resolver, row) } }
        }
        leftovers.workingFiles.forEach { part -> SharedFolderTarget.discard(part, LocalDateTime.now()) }
        leftovers.journals.forEach { journal -> settle(journal) }
    }

    /** L'utilisateur a lu ce que dit la publication [id] : elle s'oublie. */
    suspend fun dismiss(id: String) = withContext(io) {
        forget(File(folder, id))
        found.update { all -> all.filterNot { it.id == id } }
    }

    /**
     * Le sélecteur a rendu [document], et il n'y a plus rien à y mettre : l'appli est morte pendant qu'il était à l'écran.
     * Vide, comme il vient de le créer, il s'efface.
     */
    suspend fun abandon(document: Uri) = withContext(io) {
        if (claims.take(document)) {
            isGone(document)
            claims.release(document)
        }
    }

    private suspend fun settle(journal: File) {
        val story = PublicationJournal.read(journal)
        val incomplete = story?.entries.orEmpty().filterNot { it.written || isGone(it.document) }
        story?.chosen?.let(claims::release)
        val published = story?.entries.orEmpty().count { it.written }
        val nothingToSay = incomplete.isEmpty() && (published == 0 || published == story?.expected)
        if (story == null || nothingToSay) {
            forget(journal)
        } else {
            val left = InterruptedPublication(journal.name, story.expected, published, incomplete.map { it.name })
            found.update { it + left }
        }
    }

    /** Vrai si [document] n'existe plus, ou s'il était vide et vient d'être supprimé. */
    private suspend fun isGone(document: Uri): Boolean = loadOrFailure {
        when (documents.contentOf(document)) {
            Content.Missing -> true
            Content.Empty -> documents.remove(document)
            Content.Unknown -> false
        }
    }.getOrDefault(false)

    private fun forget(journal: File) {
        PublicationJournal.read(journal)?.let { DocumentLease.giveBack(resolver, claims, it.chosen) }
        journal.delete()
    }
}
