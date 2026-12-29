package com.pdftech.pdf_tech.ui.common

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.data.files.DocumentAccess
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.outputs.ChosenDocuments
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.DocumentClaims
import com.pdftech.pdf_tech.data.outputs.Draft
import com.pdftech.pdf_tech.data.outputs.NamedOutput
import com.pdftech.pdf_tech.data.outputs.OutputPublisher
import com.pdftech.pdf_tech.data.outputs.PublishResult
import com.pdftech.pdf_tech.data.outputs.PublishTarget
import com.pdftech.pdf_tech.data.outputs.PublishTargets
import com.pdftech.pdf_tech.data.recents.RecentDocument
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.PublicFiles
import com.pdftech.pdf_tech.testing.TestStore
import com.pdftech.pdf_tech.testing.allowSharedStorage
import com.pdftech.pdf_tech.testing.giveBackAllAccess
import com.pdftech.pdf_tech.testing.newRecents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/** Ce qu'un outil enregistre se retrouve dans les récents, et s'y rouvre (D-067, 6) : la vraie porte, de vrais fournisseurs. */
class NotedPublisherTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = TestStore(context)
    private val access = DocumentAccess(context)
    private val recents = newRecents(context, store, access = access)
    private val documents = FickleDocuments(context.contentResolver)
    private val source = File(context.cacheDir, "sortie.pdf").apply { writeText("%PDF-1.4") }
    private val name = "noté-${System.nanoTime()}"

    @Before
    fun prepare() {
        allowSharedStorage()
        documents.clear()
        // Sa première lecture faite, l'appli rend ce que plus rien ne tient : le cas où une permission peut se perdre.
        runBlocking { recents.giveBackForgottenAccess() }
    }

    @After
    fun clean() {
        store.close()
        source.delete()
        documents.clear()
        giveBackAllAccess(context)
        PublicFiles("PDF Tech").clear(startingWith = name)
    }

    /** Jusqu'à Android 10, une permission rendue entre la porte et les récents ne se reprendrait pas. */
    @Test
    fun anOutputSavedElsewhereIsNoted_andItsAccessNeverLetGo() {
        val chosen = documents.document("ailleurs.pdf")

        publish(1, Destination.ChosenDocument(chosen))

        assertThat(noted(1).single().ref).isEqualTo(DocumentRef.Provider(chosen))
        assertThat(context.contentResolver.persistedUriPermissions.map { it.uri }).containsExactly(chosen)
    }

    /** « Annuler » trop tard : l'original est déjà remplacé, et le taire le cacherait (D-070, 1). */
    @Test
    fun aSaveThatEndsAsItIsCancelledIsSaid_andNoted() {
        val chosen = documents.document("ailleurs.pdf")
        var result: PublishResult? = null
        runBlocking {
            lateinit var saving: Job
            val publisher = publisher(finished = { saving.cancel() })
            saving = launch { result = publisher.publish(WorkspaceRef("essai"), outputs(1), Destination.ChosenDocument(chosen)) }
        }

        assertThat(result).isInstanceOf(PublishResult.Published::class.java)
        assertThat(noted(1).single().ref).isEqualTo(DocumentRef.Provider(chosen))
    }

    @Test
    fun anOutputOfTheAppFolderIsNoted() {
        val published = publish(1, Destination.AppFolder())

        assertThat(noted(1).map(RecentDocument::ref)).containsExactly(published.files.single().ref)
    }

    /** Vingt pages découpées chasseraient de la liste tout ce que l'utilisateur ouvre : leur dossier se retrouve seul. */
    @Test
    fun severalOutputsDoNotFloodTheList() {
        publish(2, Destination.AppFolder())
        val single = publish(1, Destination.AppFolder())

        assertThat(noted(1).map(RecentDocument::ref)).containsExactly(single.files.single().ref)
    }

    private fun publish(count: Int, destination: Destination): PublishResult.Published = runBlocking {
        publisher().publish(WorkspaceRef("essai"), outputs(count), destination) as PublishResult.Published
    }

    private fun outputs(count: Int) = List(count) { NamedOutput(OutputFile("$it.pdf", OutputKind.PDF), "$name.pdf") }

    private fun noted(count: Int): List<RecentDocument> =
        runBlocking { withTimeout(NOTED_MILLIS) { recents.documents.filterNotNull().first { it.size == count } } }

    /** [finished] : ce qui arrive à l'instant où une sortie est finie. */
    private fun publisher(finished: () -> Unit = {}): NotedPublisher {
        val targets = PublishTargets(context, DocumentClaims(access), suspended = {})
        val gate = OutputPublisher(
            gate = StartupGate().apply { open() },
            io = Dispatchers.IO,
            targetOf = { destination, count, cancellation -> Telling(targets.open(destination, count, cancellation), finished) },
            reread = ChosenDocuments(context)::fingerprintOf,
            fileOf = { _, _ -> source },
        )
        return NotedPublisher(gate, access, recents, Dispatchers.IO)
    }

    private class Telling(private val target: PublishTarget, private val finished: () -> Unit) : PublishTarget by target {
        override fun create(name: String, mimeType: String): Draft {
            val draft = target.create(name, mimeType)
            return object : Draft by draft {
                override fun finish() = draft.finish().also { finished() }
            }
        }
    }

    private companion object {
        const val NOTED_MILLIS = 10_000L
    }
}
