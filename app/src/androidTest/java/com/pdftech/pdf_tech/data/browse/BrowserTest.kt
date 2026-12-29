package com.pdftech.pdf_tech.data.browse

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.SdkSuppress
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.TruthJUnit.assume
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.Documents
import com.pdftech.pdf_tech.data.settings.SettingsStore
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.FickleProvider.Mood
import com.pdftech.pdf_tech.testing.NeedsAllFiles
import com.pdftech.pdf_tech.testing.OwnOutputs
import com.pdftech.pdf_tech.testing.StrangerFile
import com.pdftech.pdf_tech.testing.TestStore
import com.pdftech.pdf_tech.testing.VirtualCard
import com.pdftech.pdf_tech.testing.allowAllFiles
import com.pdftech.pdf_tech.testing.allowSharedStorage
import com.pdftech.pdf_tech.testing.facingMediaStore
import com.pdftech.pdf_tech.testing.giveBackAllAccess
import com.pdftech.pdf_tech.testing.scan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant

/** Ce que l'écran des fichiers trouve pour de vrai (D-069) : sur le téléphone, dans ses dossiers, et chez un fournisseur. */
class BrowserTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val documents = FickleDocuments(context.contentResolver)
    private val store = TestStore(context)
    private val settings = SettingsStore(store.data, store.scope)
    private val outputs = OwnOutputs(context)
    private val stranger = StrangerFile(context, documents)

    @Before
    fun prepare() {
        documents.clear()
        allowSharedStorage()
    }

    @After
    fun clean() {
        outputs.clear()
        stranger.clear()
        documents.clear()
        giveBackAllAccess(context)
        store.close()
    }

    /** Chacun à l'adresse que les récents lui donnent : le nôtre à celle de sa publication, l'autre à son chemin (D-069, 3). */
    @Test
    @NeedsAllFiles
    fun withFullAccessThePhoneShowsEveryPdf_andOursIsTheOneWePublished() {
        val ours = outputs.publish("Le nôtre.pdf")
        val other = stranger.put(CONTENT)
        useFullAccess()

        val found = found(Place.Phone)

        val byRef = found.documents.associateBy(FoundDocument::ref)
        assertThat(byRef.keys).contains(ours)
        val document = byRef.getValue(DocumentRef.Local(other.path))
        assertThat(document.info).isEqualTo(DocumentInfo(other.name, CONTENT.size.toLong()))
        assertThat(document.modifiedAt).isGreaterThan(Instant.now().minus(Duration.ofHours(1)))
        assertThat(found.isOnlyOurs).isFalse()
    }

    /** Éteint par l'utilisateur, l'accès ne sert plus, même si Android le donne encore (D-069, 4). */
    @Test
    @NeedsAllFiles
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    fun withoutFullAccessOnlyOursAreShown_andItIsSaid() {
        allowAllFiles()
        val ours = outputs.publish("Le nôtre.pdf")
        val other = stranger.put(CONTENT)

        val found = found(Place.Phone)

        assertThat(found.isOnlyOurs).isTrue()
        assertThat(found.documents.map(FoundDocument::ref)).contains(ours)
        assertThat(found.documents.map { it.info.name }).doesNotContain(other.name)
    }

    @Test
    @SdkSuppress(maxSdkVersion = Build.VERSION_CODES.P)
    fun withoutThePermissionAnOldPhoneAsksForIt() {
        val denied = Browser(context, StorageAccess(context, settings, permitted = { false }), Dispatchers.IO)

        assertThat(runBlocking { denied.watch(Place.Phone).first() }).isEqualTo(Listing.PermissionNeeded)
    }

    @Test
    @NeedsAllFiles
    fun aFolderShowsItsPdfsAndItsFolders_andNothingHidden() {
        useFullAccess()
        val other = stranger.put(CONTENT)
        val folder = File(other.parentFile, "essai-${System.nanoTime()}")
        try {
            File(folder, "dossier").mkdirs()
            File(folder, ".caché").mkdirs()
            for (name in listOf("a.PDF", "notes.txt", ".b.pdf")) File(folder, name).writeText(name)

            val found = found(Place.Disk(folder.path))

            assertThat(found.name).isEqualTo(folder.name)
            assertThat(found.folders).containsExactly(FoundFolder(Place.Disk("${folder.path}/dossier"), "dossier"))
            assertThat(found.documents.map { it.info.name }).containsExactly("a.PDF")
            assertThat(found(Place.Disk(checkNotNull(folder.parent))).folders.map(FoundFolder::name)).contains(folder.name)
        } finally {
            folder.deleteRecursively()
        }
        assertThat(list(Place.Disk(folder.path))).isEqualTo(Listing.Gone)
    }

    /** L'explorateur commence par les volumes, chacun sous le nom qu'Android lui donne ; ce qu'il réserve ne s'y montre pas. */
    @Test
    @NeedsAllFiles
    fun theExplorerStartsFromTheVolumes_andStopsAtWhatAndroidReserves() {
        useFullAccess()

        val volumes = found(Place.Volumes).folders

        assertThat(volumes.first().place).isEqualTo(Place.Disk(storage.path))
        val phone = found(volumes.first().place)
        assertThat(phone.name).isEqualTo(volumes.first().name)
        assertThat(phone.folders.map(FoundFolder::name)).contains("Download")
        assertThat(found(Place.Disk("$storage/Android")).folders.map(FoundFolder::name)).containsNoneOf("data", "obb")
        val ourFiles = checkNotNull(context.getExternalFilesDir(null))
        assertThat(list(Place.Disk(ourFiles.path))).isEqualTo(Listing.Closed)
        assertThat(list(Place.Disk(context.filesDir.path))).isEqualTo(Listing.Closed)
    }

    /** Une carte SD se parcourt, se lit et se prête comme le téléphone ; ses PDF sont parmi les siens (D-069, 7 et 10). */
    @Test
    @NeedsAllFiles
    fun aCardIsSeenReadAndLentLikeThePhone() {
        useFullAccess()
        val card = VirtualCard()
        try {
            card.insert()
            val file = card.put("essai-${System.nanoTime()}.pdf")
            scan(context, file)
            val ref = DocumentRef.Local(file.path)

            val volumes = found(Place.Volumes).folders
            assertThat(volumes.map(FoundFolder::place)).containsExactly(Place.Disk(storage.path), Place.Disk(card.directory.path)).inOrder()
            val inside = found(volumes.last().place)
            assertThat(inside.name).isEqualTo(volumes.last().name)
            assertThat(inside.documents.map(FoundDocument::ref)).containsExactly(ref)
            assertThat(found(Place.Phone).documents.map(FoundDocument::ref)).contains(ref)

            val lent = checkNotNull(runBlocking { Documents(context, Dispatchers.IO).lend(ref) })
            assertThat(context.contentResolver.openInputStream(lent)?.use { it.readBytes() }).isEqualTo(file.readBytes())
            val ourFiles = context.getExternalFilesDirs(null).last()
            assertThat(ourFiles.path).startsWith(card.directory.path)
            assertThat(list(Place.Disk(ourFiles.path))).isEqualTo(Listing.Closed)
        } finally {
            card.remove()
        }
    }

    @Test
    fun withoutFullAccessNoFolderIsRead() {
        assertThat(list(Place.Volumes)).isEqualTo(Listing.Closed)
        assertThat(list(Place.Disk(storage.path))).isEqualTo(Listing.Closed)
    }

    /** Un fournisseur ne dit pas toujours qu'un PDF en est un : son nom suffit. */
    @Test
    fun aChosenFolderAndTheFoldersInsideAreReadFromTheirProvider() {
        documents.document("Contrat.pdf", CONTENT)
        documents.document("Notes.txt")
        documents.document("Reçus/SCAN.PDF")
        val chosen = Place.Tree.chosen(documents.grantTree())

        val root = found(chosen)

        assertThat(root.name).isEqualTo("racine")
        assertThat(root.documents.map(FoundDocument::info)).containsExactly(DocumentInfo("Contrat.pdf", CONTENT.size.toLong()))
        assertThat(root.documents.single().ref).isEqualTo(DocumentRef.Provider(inTree("Contrat.pdf")))
        val folder = root.folders.single()
        assertThat(folder).isEqualTo(FoundFolder(Place.Tree(inTree("Reçus")), "Reçus"))
        assertThat(found(folder.place).documents.single().ref).isEqualTo(DocumentRef.Provider(inTree("Reçus/SCAN.PDF")))
    }

    @Test
    fun aFolderNobodyLetsUsReadIsClosed_andAMissingOneIsGone() {
        val neverGiven = DocumentsContract.buildTreeDocumentUri(documents.authority, "jamais confié")
        documents.grantTree()

        assertThat(list(Place.Tree.chosen(neverGiven))).isEqualTo(Listing.Closed)
        assertThat(list(Place.Tree(inTree("parti")))).isEqualTo(Listing.Gone)
    }

    /** Un fournisseur en ligne rend d'abord ce qu'il a, puis prévient d'ordinaire (D-070, 4). */
    @Test
    fun aFolderStillLoadingIsReadAgain_evenIfItsProviderForgetsToSaySo() {
        documents.document("Contrat.pdf", CONTENT)
        val chosen = Place.Tree.chosen(documents.grantTree())

        for ((mood, limit) in listOf(Mood.LoadsThenTells to TOLD_MILLIS, Mood.LoadsThenForgets to STUCK_MILLIS)) {
            documents.mood(mood)
            val answers = runBlocking { withTimeout(limit) { browser().watch(chosen).toList() } }.map { it as Listing.Found }

            assertThat(answers.map { it.isLoading to it.documents.size }).containsExactly(true to 0, false to 1).inOrder()
        }
    }

    /** Là où l'identifiant est le chemin, deux fichiers de même nom n'en ont qu'un ; l'écran, lui, refuse deux fois la même clé. */
    @Test
    fun whatAProviderRepeatsIsShownOnce() {
        documents.document("Contrat.pdf")
        documents.document("Reçus/a.pdf")
        documents.mood(Mood.RepeatsItself)

        val found = found(Place.Tree.chosen(documents.grantTree()))

        assertThat(found.documents).hasSize(1)
        assertThat(found.folders).hasSize(1)
    }

    /** Une panne n'est ni un dossier vide, ni un dossier parti (D-070, 4). */
    @Test
    fun aProviderThatBreaksIsAFailure() {
        documents.mood(Mood.BreaksWhileListing)

        assertThat(list(Place.Tree.chosen(documents.grantTree()))).isEqualTo(Listing.Failed)
    }

    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    fun aMuteMediaStoreIsAFailure() {
        assertThat(list(Place.Phone, context.facingMediaStore { null })).isEqualTo(Listing.Failed)
    }

    /** Rouverte après une mort, l'appli ne dit pas éteint un accès qu'elle n'a pas encore lu, ni ne l'attend sans fin (D-070, 5). */
    @Test
    fun theSettingIsReadBeforeTheAccess_butNotWaitedForForever() {
        assume().that(Build.VERSION.SDK_INT).isNotEqualTo(Build.VERSION_CODES.Q)
        runBlocking { settings.chooseFullStorage(isOn = true) }

        val late = volumesOnceSettingsAre {
            delay(LATE_MILLIS)
            emitAll(store.data.data)
        }

        assertThat(late).isInstanceOf(Listing.Found::class.java)
        assertThat(volumesOnceSettingsAre { awaitCancellation() }).isEqualTo(Listing.Closed)
    }

    /** Sinon le même document serait deux fois dans les récents (D-069, 3 ; D-070, 11). */
    @Test
    @NeedsAllFiles
    fun theExplorerGivesOurOutputsTheAddressOfTheirPublication() {
        val ours = outputs.publish("Le nôtre.pdf")
        useFullAccess()

        assertThat(found(Place.Disk(outputs.directory.path)).documents.map(FoundDocument::ref)).containsExactly(ours)
    }

    /** L'écran quitté, un dossier de milliers de fichiers cesse de se lire (D-070, 6). */
    @Test
    @NeedsAllFiles
    fun aFolderStopsBeingReadOnceCancelled() {
        useFullAccess()
        val folder = checkNotNull(stranger.put(CONTENT).parent)
        val cancelled = CancellationSignal().apply { cancel() }

        assertThrows(OperationCanceledException::class.java) {
            DiskFolders(context, StorageAccess(context, settings)).list(folder, cancelled)
        }
    }

    private fun inTree(name: String): Uri = DocumentsContract.buildDocumentUriUsingTree(documents.tree, name)

    private fun useFullAccess() {
        assume().that(Build.VERSION.SDK_INT).isNotEqualTo(Build.VERSION_CODES.Q)
        allowAllFiles()
        runBlocking {
            settings.chooseFullStorage(isOn = true)
            settings.awaitWritten()
        }
    }

    private fun list(place: Place, context: Context = this.context): Listing =
        runBlocking { browser(context).watch(place).first() }

    private fun browser(context: Context = this.context) = Browser(context, StorageAccess(context, settings), Dispatchers.IO)

    /** Ce que l'explorateur montre d'abord, l'accès complet donné, quand les réglages se lisent par [read]. */
    private fun volumesOnceSettingsAre(read: suspend FlowCollector<Preferences>.() -> Unit): Listing = runBlocking {
        val access = StorageAccess(context, SettingsStore(ReadOnlyData(flow(read)), store.scope), permitted = { true })
        withTimeout(STUCK_MILLIS) { Browser(context, access, Dispatchers.IO).watch(Place.Volumes).first() }
    }

    private class ReadOnlyData(override val data: Flow<Preferences>) : DataStore<Preferences> {
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            throw UnsupportedOperationException("en lecture seule")
    }

    private fun found(place: Place) = list(place) as Listing.Found

    private companion object {
        val CONTENT = "%PDF-1.4 essai".toByteArray()
        const val LATE_MILLIS = 500L

        /** Moins que ce que l'appli attend d'un fournisseur qui oublie de prévenir. */
        const val TOLD_MILLIS = 4_000L
        const val STUCK_MILLIS = 20_000L

        @Suppress("DEPRECATION") // Le chemin réel, que l'accès complet permet de lire.
        val storage: File = Environment.getExternalStorageDirectory().canonicalFile
    }
}
