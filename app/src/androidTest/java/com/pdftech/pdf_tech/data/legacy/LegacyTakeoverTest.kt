package com.pdftech.pdf_tech.data.legacy

import android.content.Context
import android.os.Environment
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.recents.RecentDocument
import com.pdftech.pdf_tech.data.recents.RecentsCipher
import com.pdftech.pdf_tech.data.recents.RecentsEntry
import com.pdftech.pdf_tech.data.settings.AppSettings
import com.pdftech.pdf_tech.data.settings.SettingsEntries
import com.pdftech.pdf_tech.data.settings.ThemeChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.KeyStoreException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** La reprise des données de la 1.x, dans ses trois issues, coupée, manquée, ou muette (D-065, B). */
class LegacyTakeoverTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val root = File(context.cacheDir, "takeover-test")
    private val cache = File(root, "cache")
    private val home = File(root, "files/legacy")
    private val scope = CoroutineScope(Dispatchers.IO)
    private lateinit var data: DataStore<Preferences>
    private val picked = File(cache, "file_picker/1798471579032/facture.pdf")
    private val sheltered = File(home, "file_picker/1798471579032/facture.pdf")

    @Before
    fun prepare() {
        root.deleteRecursively()
        picked.parentFile!!.mkdirs()
        picked.writeText("facture")
        data = PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(root, "test.preferences_pb") })
    }

    @After
    fun clean() {
        scope.cancel()
        root.deleteRecursively()
    }

    @Test
    fun settingsRecentsAndTheirCopiesAreTakenOver() = runBlocking {
        takeover { whole() }.run()

        assertThat(outcome()).isEqualTo("whole")
        assertThat(settings()).isEqualTo(AppSettings(ThemeChoice.Dark, nightReading = true, fullStorage = false))
        val download = "${Environment.getExternalStorageDirectory()}/Download/a.pdf"
        assertThat(recents()).containsExactly(
            RecentDocument(DocumentRef.Local(sheltered.path), "facture.pdf", 7, openedAt(12), isFavorite = true, page = 4),
            RecentDocument(DocumentRef.Local(download), "a.pdf", 9, openedAt(11)),
        ).inOrder()
        assertThat(sheltered.readText()).isEqualTo("facture")
        assertThat(picked.exists()).isFalse()
    }

    @Test
    fun aFirstInstallNotesItAndTakesNothing() = runBlocking {
        takeover { null }.run()

        assertThat(outcome()).isEqualTo("nothing")
        assertThat(settings()).isEqualTo(AppSettings())
        assertThat(recents()).isEmpty()
    }

    @Test
    fun anUnreadableEntryIsToldFromTheRest() = runBlocking {
        takeover { FlutterValues(values, isWhole = false) }.run()

        assertThat(outcome()).isEqualTo("partial")
        assertThat(settings().theme).isEqualTo(ThemeChoice.Dark)
    }

    /** Noté, elle ne se refait pas : elle rétablirait ce que l'utilisateur a changé ou retiré depuis. */
    @Test
    fun onceDone_itIsNeverDoneAgain() = runBlocking {
        takeover { whole() }.run()

        takeover { error("relu") }.run()

        assertThat(outcome()).isEqualTo("whole")
    }

    /** Une panne passagère ne note rien, autant de fois qu'elle dure ; le jour où tout répond, rien ne manque. */
    @Test
    fun aFailureIsTriedAgain_withoutLimit() = runBlocking<Unit> {
        repeat(LegacyTakeover.MAX_BEGUN + 2) {
            assertThrows(KeyStoreException::class.java) {
                runBlocking { takeover { throw KeyStoreException("le Keystore ne répond pas") }.run() }
            }
        }
        assertThat(outcome()).isNull()

        takeover { whole() }.run()

        assertThat(outcome()).isEqualTo("whole")
        assertThat(recents()).hasSize(2)
    }

    /** Trois vies de l'appli finies en pleine reprise : la suivante s'ouvre sans la tenter, une nouvelle version réessaie. */
    @Test
    fun attemptsThatNeverReturnStop_untilTheNextVersion() = runBlocking {
        repeat(LegacyTakeover.MAX_BEGUN) {
            // Une `Error` traverse tout, comme la mort du processus.
            assertThrows(StackOverflowError::class.java) { runBlocking { takeover { throw StackOverflowError() }.run() } }
        }

        takeover { error("tenté encore") }.run()
        assertThat(outcome()).isNull()

        takeover(version = 2) { whole() }.run()
        assertThat(outcome()).isEqualTo("whole")
    }

    /** Mort entre le déplacement des copies et l'écriture : au passage suivant, le récent vise la copie déjà à l'abri. */
    @Test
    fun cutAfterTheMoves_itFindsTheCopiesWhereTheyAre() = runBlocking {
        LegacyCopies(cache, home, root).locate(picked.path)
        check(!picked.exists())

        takeover { whole() }.run()

        assertThat(recents().first().ref).isEqualTo(DocumentRef.Local(sheltered.path))
    }

    /** Ce que l'utilisateur a fait dans la 2.0 avant que la reprise ne réussisse gagne. */
    @Test
    fun whatIsAlreadyThereWins() = runBlocking {
        val opened = RecentDocument(DocumentRef.Local(sheltered.path), "facture.pdf", 8, Instant.now(), page = 1)
        data.edit { preferences ->
            SettingsEntries.complete(preferences, AppSettings(theme = ThemeChoice.Light))
            RecentsEntry().put(preferences, listOf(opened))
        }

        takeover { whole() }.run()

        assertThat(settings().theme).isEqualTo(ThemeChoice.Light)
        assertThat(recents().first()).isEqualTo(opened.copy(openedAt = Instant.ofEpochMilli(opened.openedAt.toEpochMilli())))
        assertThat(recents()).hasSize(2)
    }

    /** Le Keystore qui relit la 1.x, mais ne scelle plus pour nous : ni réglages, ni issue, l'essai se refera en entier. */
    @Test
    fun theWriteIsAllOrNothing() = runBlocking<Unit> {
        val mute = RecentsEntry(RecentsCipher { throw KeyStoreException("le Keystore ne répond pas") })

        assertThrows(KeyStoreException::class.java) { runBlocking { takeover(recents = mute) { whole() }.run() } }

        assertThat(outcome()).isNull()
        assertThat(settings()).isEqualTo(AppSettings())
    }

    /** L'effacement ne se fie pas à ce qui a été mis à l'abri un autre jour (D-065, D1). */
    @Test
    fun clearingTheCacheFirstSheltersWhatMayBeModified() {
        val modified = File(cache, "incoming/2/annoté.pdf").apply { parentFile!!.mkdirs() }.apply { writeText("annoté") }
        // Un renommage date le dossier après le fichier.
        modified.setLastModified(modified.parentFile!!.lastModified() - 10_000)

        LegacyCopies(cache, home, root).clear()

        assertThat(File(home, "incoming/2/annoté.pdf").readText()).isEqualTo("annoté")
        assertThat(modified.exists()).isFalse()
    }

    /** Un cache compté à part, ou d'un autre système de fichiers, refuse le renommage : la copie passe quand même, entière. */
    @Test
    fun aCopyCrossesFileSystems() {
        val elsewhere = File(checkNotNull(context.externalCacheDir), "takeover-test")
        val copy = File(elsewhere, "incoming/1798471481606/reçu.pdf").apply { parentFile!!.mkdirs() }
        try {
            copy.writeText("reçu")

            val copies = LegacyCopies(elsewhere, home, root)
            val found = File(copies.locate(copy.path))
            copies.settle()

            assertThat(found).isEqualTo(File(home, "incoming/1798471481606/reçu.pdf"))
            assertThat(found.readText()).isEqualTo("reçu")
            assertThat(found.parentFile!!.list()).asList().containsExactly("reçu.pdf")
            assertThat(copy.exists()).isFalse()
        } finally {
            elsewhere.deleteRecursively()
        }
    }

    private fun takeover(version: Int = 1, recents: RecentsEntry = RecentsEntry(), read: () -> FlutterValues?) = LegacyTakeover(
        data,
        LegacyCopies(cache, home, Environment.getExternalStorageDirectory()),
        read,
        Dispatchers.IO,
        version,
        recents,
    )

    private fun whole() = FlutterValues(values, isWhole = true)

    private suspend fun outcome() = data.data.first()[LegacyTakeover.OUTCOME]

    private suspend fun settings() = SettingsEntries.of(data.data.first())

    private suspend fun recents() = RecentsEntry().of(data.data.first())

    private fun openedAt(hour: Int): Instant = LocalDateTime.of(2026, 12, 4, hour, 0).atZone(ZoneId.systemDefault()).toInstant()

    private fun recent(path: String, size: Long, hour: Int, isFavorite: Boolean) = JSONObject()
        .put("path", path)
        .put("name", File(path).name)
        .put("lastOpened", "2026-12-04T$hour:00:00.000000")
        .put("sizeBytes", size)
        .put("isFavorite", isFavorite)
        .toString()

    private val values = mapOf(
        "theme_mode" to "dark",
        "secure_night_mode_pdf" to "true",
        "secure_recent_files" to JSONArray(
            listOf(
                recent(picked.path, size = 7, hour = 12, isFavorite = true),
                recent("/sdcard/Download/a.pdf", size = 9, hour = 11, isFavorite = false),
            ),
        ).toString(),
        "secure_last_page_${dartHashOf(picked.path)}" to "5",
    )
}
