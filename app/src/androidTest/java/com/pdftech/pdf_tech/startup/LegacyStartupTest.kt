package com.pdftech.pdf_tech.startup

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.PdfTechApplication
import com.pdftech.pdf_tech.core.AppProcess
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.data.legacy.FlutterValues
import com.pdftech.pdf_tech.data.legacy.LegacyCopies
import com.pdftech.pdf_tech.data.legacy.LegacyDocument
import com.pdftech.pdf_tech.data.legacy.LegacyDocuments
import com.pdftech.pdf_tech.data.legacy.LegacyFolders
import com.pdftech.pdf_tech.data.legacy.LegacyLeftovers
import com.pdftech.pdf_tech.data.legacy.LegacyTakeover
import com.pdftech.pdf_tech.data.outputs.OutputPublisher
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import com.pdftech.pdf_tech.data.recents.RecentsEntry
import com.pdftech.pdf_tech.data.settings.SettingsStore
import com.pdftech.pdf_tech.testing.FlutterSandbox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.KeyStoreException
import java.util.concurrent.CountDownLatch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** Ce que la 1.x a laissé, repris ou effacé au démarrage, dans le vrai bac à sable de l'appli (D-065, B3 et D). */
class LegacyStartupTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val sandbox = FlutterSandbox(context)
    private val store = File(context.filesDir, "startup-test.preferences_pb")
    private val scope = CoroutineScope(Dispatchers.IO)
    private lateinit var data: DataStore<Preferences>
    private lateinit var documents: LegacyDocuments

    @Before
    fun prepare() {
        clear()
        data = PreferenceDataStoreFactory.create(scope = scope, produceFile = { store })
    }

    @After
    fun clean() {
        scope.cancel()
        clear()
    }

    /** L'appli installée le fait d'elle-même : sans cela, rien ne serait jamais repris. */
    @Test
    fun theAppItselfLooksForTheOldData() = runBlocking {
        val store = File(context.filesDir, "datastore/app.preferences_pb")

        withTimeout(STARTUP_MILLIS) {
            (context as PdfTechApplication).legacyStartup.awaitTakeover()
            while (!store.exists() || "nothing" !in store.readText(Charsets.ISO_8859_1)) delay(POLL_MILLIS)
        }
    }

    @Test
    fun onceEverythingIsTaken_theLeftoversGo_theDocumentsAndTheSourceStay() = runBlocking<Unit> {
        sandbox.write(mapOf("theme_mode" to "dark"))
        layOut()

        start { FlutterValues(mapOf("theme_mode" to "dark"), isWhole = true) }

        assertThat(left()).containsExactly(
            "app_flutter/fusion.pdf",
            "files/legacy/file_picker/1/annoté.pdf",
            "shared_prefs/FlutterSecureStorage.xml",
        )
        assertThat(sandbox.hasMasterKey).isTrue()
        assertThat(shown()).containsExactly("fusion.pdf", "annoté.pdf")
    }

    /** La source ne s'est pas lue : rien ne s'efface qui servirait à un autre essai, sauf ce qui n'aurait jamais dû rester. */
    @Test
    fun whenNothingCouldBeTaken_onlyTheExposedCopiesGo() = runBlocking<Unit> {
        layOut()

        start { throw KeyStoreException("le Keystore ne répond pas") }

        assertThat(left()).containsExactly(
            "app_flutter/fusion.pdf",
            "app_flutter/fusion.pdf.tmp",
            "app_flutter/tessdata/fra.traineddata",
            "cache/incoming/2/lu.pdf",
            "files/legacy/file_picker/1/annoté.pdf",
            "shared_prefs/FlutterSharedPreferences.xml",
            "shared_prefs/com.google.android.gms.signin.xml",
        )
        assertThat(shown()).containsExactly("fusion.pdf", "annoté.pdf")
    }

    /** Jusqu'à la 1.13.1, « Créer » et « Annoter » y écrivaient quand leur dossier leur manquait. */
    @Test
    fun theFallbackFolderOfTheOldToolsIsLookedInToo() = runBlocking<Unit> {
        val folder = File(context.getExternalFilesDir(null), "output").apply { mkdirs() }
        try {
            File(folder, "document_1.pdf").writeText("créé")

            start { null }

            assertThat(shown()).containsExactly("document_1.pdf")
        } finally {
            folder.deleteRecursively()
        }
    }

    /** Une entrée illisible le sera peut-être par une version suivante : ses restes l'attendent. */
    @Test
    fun aPartialTakeoverKeepsTheLeftovers() = runBlocking<Unit> {
        layOut()

        start { FlutterValues(emptyMap(), isWhole = false) }

        assertThat(left()).contains("cache/incoming/2/lu.pdf")
    }

    /** Le Keystore ne rend pas la main : les documents se montrent quand même, l'écran s'ouvre, et rien ne s'efface encore. */
    @Test
    fun aTakeoverThatHangsHidesNothing() = runBlocking<Unit> {
        layOut()
        val answer = CountDownLatch(1)
        val startup = startupWith(patience = 100.milliseconds) {
            answer.await()
            null
        }

        startup.begin(AppProcess.Main)
        withTimeout(STARTUP_MILLIS) { documents.documents.filterNotNull().first() }

        assertThat(shown()).containsExactly("fusion.pdf", "annoté.pdf")
        assertThat(left()).contains("app_flutter/fusion.pdf.tmp")

        // Enfin répondu : ce qui a changé pendant l'attente se montre, et les restes partent.
        file("app_flutter/coupe.pdf").writeText("arrivé entre-temps")
        answer.countDown()
        withTimeout(STARTUP_MILLIS) { startup.work?.join() }

        assertThat(shown()).containsExactly("fusion.pdf", "annoté.pdf", "coupe.pdf")
        assertThat(left()).doesNotContain("app_flutter/fusion.pdf.tmp")
    }

    @Test
    fun theScreenDoesNotWaitForATakeoverThatHangs() = runBlocking<Unit> {
        val answer = CountDownLatch(1)
        val startup = startupWith(patience = STARTUP_MILLIS.milliseconds) {
            answer.await()
            null
        }
        startup.begin(AppProcess.Main)

        try {
            withTimeout(SCREEN_MILLIS) { ThemeReady(startup, SettingsStore(data, scope)).await() }
        } finally {
            answer.countDown()
            startup.work?.join()
        }
    }

    @Test
    fun anUnnamedProcessTouchesNothing() = runBlocking<Unit> {
        layOut()
        val before = left()

        start(AppProcess.Unknown) { error("lu") }

        assertThat(left()).containsExactlyElementsIn(before)
    }

    /** Le bac à sable d'une 1.x : un document, une copie annotée, une autre seulement lue, et des restes. */
    private fun layOut() {
        listOf(
            "app_flutter/fusion.pdf",
            "app_flutter/fusion.pdf.tmp",
            "app_flutter/tessdata/fra.traineddata",
            "app_flutter/decrypted/secret.pdf",
            "cache/incoming/2/lu.pdf",
            "cache/file_picker/1/annoté.pdf",
            "cache/share_plus/partagé.pdf",
            "cache/ocr_session_1/page.png",
            "cache/texte_extrait_1.txt",
            "cache/texte_extrait.txt",
        ).forEach { path -> file(path).apply { parentFile!!.mkdirs() }.writeText(path) }
        file("cache/incoming/2").setLastModified(file("cache/incoming/2/lu.pdf").lastModified() - 1_000)
        listOf("FlutterSharedPreferences", "com.google.android.gms.signin").forEach { name ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().putString("clé", "valeur").commit()
        }
    }

    private suspend fun start(process: AppProcess = AppProcess.Main, read: () -> FlutterValues?) {
        val startup = startupWith(patience = STARTUP_MILLIS.milliseconds, read)
        startup.begin(process)
        withTimeout(STARTUP_MILLIS) {
            // Quoi que donne la reprise : l'écran l'attend.
            startup.awaitTakeover()
            startup.work?.join()
        }
    }

    private fun startupWith(patience: Duration, read: () -> FlutterValues?): LegacyStartup {
        documents = LegacyDocuments(
            folders = LegacyFolders(context),
            publisher = OutputPublisher(
                gate = StartupGate(),
                io = Dispatchers.IO,
                targetOf = { _, _, _ -> error("rien ne se publie au démarrage") },
                reread = { error("rien ne se publie au démarrage") },
                fileOf = { _, _ -> error("rien ne se publie au démarrage") },
            ),
            recents = RecentDocuments(data, RecentsEntry(), Dispatchers.IO, scope),
            data = data,
            io = Dispatchers.IO,
            scope = scope,
        )
        val takeover = LegacyTakeover(data, LegacyCopies(context), read, Dispatchers.IO, appVersion = 1)
        return LegacyStartup(takeover, documents, LegacyLeftovers(context, Dispatchers.IO), scope, patience)
    }

    private fun shown() = checkNotNull(documents.documents.value).map(LegacyDocument::name)

    /** Les fichiers de la 1.x encore là, et ce que l'appli en a mis à l'abri. */
    private fun left(): List<String> = PLACES.map(::file)
        .flatMap { place -> place.walkTopDown().filter(File::isFile).toList() }
        .map { it.relativeTo(context.dataDir).path }

    private fun file(path: String) = File(context.dataDir, path)

    private fun clear() {
        store.delete()
        sandbox.clear()
        listOf("FlutterSharedPreferences", "com.google.android.gms.signin").forEach(context::deleteSharedPreferences)
        PLACES.forEach { file(it).deleteRecursively() }
    }

    private companion object {
        const val STARTUP_MILLIS = 15_000L
        const val POLL_MILLIS = 20L

        /** Les deux secondes de [ThemeReady], et de quoi laisser un téléphone lent les compter. */
        const val SCREEN_MILLIS = 6_000L

        val PLACES = listOf(
            "app_flutter",
            "cache/file_picker",
            "cache/incoming",
            "cache/share_plus",
            "cache/ocr_session_1",
            "cache/texte_extrait_1.txt",
            "cache/texte_extrait.txt",
            "files/legacy",
            "shared_prefs/FlutterSecureStorage.xml",
            "shared_prefs/FlutterSharedPreferences.xml",
            "shared_prefs/com.google.android.gms.signin.xml",
        )
    }
}
