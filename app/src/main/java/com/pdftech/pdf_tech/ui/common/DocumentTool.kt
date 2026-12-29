package com.pdftech.pdf_tech.ui.common

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.Documents
import com.pdftech.pdf_tech.data.files.FileNames
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.InterruptedPublications
import com.pdftech.pdf_tech.data.outputs.NamedOutput
import com.pdftech.pdf_tech.data.recents.ListedDocument
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import com.pdftech.pdf_tech.data.work.WorkFolders
import com.pdftech.pdf_tech.engine.client.Engine
import com.pdftech.pdf_tech.engine.contract.DocumentRequest
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Passwords
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Sous quel nom un écran reçoit et garde son document : l'argument de sa route, et la clé de son état sauvegardé. */
const val DOCUMENT_ARGUMENT = "document"

/** Le document choisi ; [info] est nul tant que son fournisseur n'a pas répondu. */
data class ChosenDocument(val ref: DocumentRef, val info: DocumentInfo?)

/**
 * Ce qu'ont en commun les outils qui modifient un document (D-063, F8) : le document choisi, gardé dans [saved] si l'appli
 * meurt en arrière-plan, ou reçu de l'écran d'avant, sa description, son entrée dans les récents, et la suite de l'outil
 * ([run]). Le ViewModel d'un outil n'y ajoute que ses options et sa demande. [abandon] efface un document que le sélecteur a
 * créé, et où il n'y a plus rien à mettre.
 */
class DocumentTool(
    private val scope: CoroutineScope,
    private val saved: SavedStateHandle,
    private val documents: Documents,
    private val recents: RecentDocuments,
    val run: ToolRun,
    private val abandon: suspend (Uri) -> Unit,
) : AutoCloseable by run {
    private val chosen = MutableStateFlow<ChosenDocument?>(null)

    /** Ceux du document choisi, oubliés avec lui ; en mémoire seulement, jamais dans [saved] (R-16). */
    private var passwords = Passwords()

    /** Ce que l'écran demandait quand ils ont été donnés ; nul si rien ne l'a été pour ce document. */
    private var answered: PasswordNeed? = null

    val document: StateFlow<ChosenDocument?> = chosen.asStateFlow()

    /** Ceux qu'on propose tant qu'aucun n'est choisi. */
    val offered: Flow<List<ListedDocument>> = recents.watch(checks = emptyFlow())

    init {
        scope.launch {
            saved.getStateFlow<DocumentRef?>(DOCUMENT_ARGUMENT, null).collectLatest { ref ->
                chosen.value = ref?.let { ChosenDocument(it, info = null) }
                if (ref != null) {
                    recents.add(ref)
                    chosen.value = ChosenDocument(ref, documents.describe(ref))
                }
            }
        }
    }

    /** Prend [ref], et oublie ce que l'essai précédent a donné. */
    fun choose(ref: DocumentRef) {
        saved[DOCUMENT_ARGUMENT] = ref
        passwords = Passwords()
        answered = null
        run.restart()
    }

    /** Le mot de passe à demander pour lever [problem] ; nul si aucun ne le lève. */
    fun passwordNeed(problem: ToolProblem): PasswordNeed? = problem.passwordNeed(answered)

    /** Les essais suivants sur ce document porteront [given], tapés pour répondre à [need]. */
    fun unlock(given: Passwords, need: PasswordNeed) {
        passwords = given
        answered = need
    }

    /** Traite le document choisi : [request] fait la demande, la sortie prend son nom suivi de [suffix]. */
    fun start(suffix: String, request: (InputRef, WorkspaceRef, Passwords) -> DocumentRequest) {
        val ref = saved.get<DocumentRef>(DOCUMENT_ARGUMENT) ?: return
        val given = passwords
        val task = ToolTask(
            inputs = documents.opener(mapOf(INPUT to ref)),
            request = { workspace -> request(INPUT, workspace, given) },
            names = { outputs ->
                val name = FileNames.output(chosen.value?.info?.name, suffix)
                outputs.files.map { NamedOutput(it, name) }
            },
        )
        run.start(task)
    }

    /** Enregistre la sortie dans [document], que le sélecteur vient de rendre. */
    fun saveInto(document: Uri) {
        if (run.state.value is ToolState.Finished) {
            run.save(Destination.ChosenDocument(document))
        } else {
            // L'appli est morte pendant que le sélecteur était à l'écran, et la sortie avec elle.
            scope.launch { abandon(document) }
        }
    }

    private companion object {
        val INPUT = InputRef(0)
    }
}

/** Fait un [DocumentTool] pour le ViewModel de chaque outil. */
class DocumentTools @Inject constructor(
    private val engine: Engine,
    private val work: WorkFolders,
    private val publisher: NotedPublisher,
    private val documents: Documents,
    private val recents: RecentDocuments,
    private val interrupted: InterruptedPublications,
) {
    fun create(scope: CoroutineScope, saved: SavedStateHandle): DocumentTool =
        DocumentTool(
            scope = scope,
            saved = saved,
            documents = documents,
            recents = recents,
            run = ToolRun(scope, engine, work::lease, publisher::publish),
            abandon = interrupted::abandon,
        )
}
