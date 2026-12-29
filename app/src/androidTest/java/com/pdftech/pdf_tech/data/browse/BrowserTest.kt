package com.pdftech.pdf_tech.data.browse

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.SdkSuppress
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.TruthJUnit.assume
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.settings.SettingsStore
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.NeedsAllFiles
import com.pdftech.pdf_tech.testing.OwnOutputs
import com.pdftech.pdf_tech.testing.StrangerFile
import com.pdftech.pdf_tech.testing.TestStore
import com.pdftech.pdf_tech.testing.allowAllFiles
import com.pdftech.pdf_tech.testing.allowSharedStorage
import com.pdftech.pdf_tech.testing.giveBackAllAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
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

        assertThat(runBlocking { denied.list(Place.Phone) }).isEqualTo(Listing.PermissionNeeded)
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
            assertThat(found.documents.map(FoundDocument::ref)).containsExactly(DocumentRef.Local("${folder.path}/a.PDF"))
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

    private fun inTree(name: String): Uri = DocumentsContract.buildDocumentUriUsingTree(documents.tree, name)

    private fun useFullAccess() {
        assume().that(Build.VERSION.SDK_INT).isNotEqualTo(Build.VERSION_CODES.Q)
        allowAllFiles()
        runBlocking {
            settings.chooseFullStorage(isOn = true)
            settings.awaitWritten()
        }
    }

    private fun list(place: Place): Listing = runBlocking {
        settings.awaitWritten()
        Browser(context, StorageAccess(context, settings), Dispatchers.IO).list(place)
    }

    private fun found(place: Place) = list(place) as Listing.Found

    private companion object {
        val CONTENT = "%PDF-1.4 essai".toByteArray()

        @Suppress("DEPRECATION") // Le chemin réel, que l'accès complet permet de lire.
        val storage: File = Environment.getExternalStorageDirectory().canonicalFile
    }
}
