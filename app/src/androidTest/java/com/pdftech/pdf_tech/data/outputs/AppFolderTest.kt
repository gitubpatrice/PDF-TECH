package com.pdftech.pdf_tech.data.outputs

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.SdkSuppress
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.testing.PublicFiles
import com.pdftech.pdf_tech.testing.allowSharedStorage
import com.pdftech.pdf_tech.testing.newClaims
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

/**
 * `Documents/PDF Tech/` pour de vrai, par la voie de l'Android qui tourne (D-063, E2 et E3) : MediaStore, ou des fichiers
 * avec leur permission. Chaque test publie dans un dossier à lui.
 */
class AppFolderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val resolver = context.contentResolver
    private val folder = "essai-${System.nanoTime()}"
    private val onDisk = PublicFiles("PDF Tech/$folder")
    private val source = File(context.cacheDir, "source.pdf")
    private val drafts = mutableListOf<Draft>()

    @Before
    fun prepare() {
        source.writeBytes(BYTES)
        allowSharedStorage()
    }

    @After
    fun clean() {
        drafts.forEach { runCatching { it.remove() } }
        onDisk.clear()
        source.delete()
    }

    @Test
    fun anOutputLandsInTheAppFolderUnderItsName() {
        val file = publish("Contrat.pdf", PDF)

        assertThat(file.name).isEqualTo("Contrat.pdf")
        assertThat(bytesOf(file.uri)).isEqualTo(BYTES)
        assertThat(onDisk.names()).containsExactly("Contrat.pdf")
    }

    @Test
    fun aNameAlreadyTakenGetsANumberAndTheFirstFileIsKept() {
        val first = publish("Contrat.pdf", PDF)
        source.writeText("autre")
        val second = publish("Contrat.pdf", PDF)

        assertThat(second.name).isEqualTo("Contrat (1).pdf")
        assertThat(bytesOf(first.uri)).isEqualTo(BYTES)
        assertThat(bytesOf(second.uri)).isEqualTo("autre".toByteArray())
    }

    /**
     * Effacés par un explorateur, les fichiers laissent dans MediaStore leurs lignes, auxquelles leurs noms se heurtent : toujours
     * sous Android 10. Depuis Android 11, il peut remarquer l'effacement, selon l'état du téléphone : les noms sont alors libres.
     */
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    fun aNameWhoseFileWasErasedBehindOurBackGetsTheDate() {
        val erased = List(2) { publish("Contrat.pdf", PDF) }
        onDisk.eraseBehindMediaStore()
        val left = erased.count { pathOf(it.uri) != null }

        val names = List(2) { publish("Contrat.pdf", PDF).name }

        assertThat(left).isAnyOf(erased.size, if (Build.VERSION.SDK_INT > Build.VERSION_CODES.Q) 0 else erased.size)
        val first = if (left == 0) "Contrat.pdf" else DATED
        assertThat(names).containsExactly(first, first.replace(".pdf", " (1).pdf")).inOrder()
        assertThat(onDisk.names()).containsExactlyElementsIn(names)
        assertThat(erased.count { pathOf(it.uri) != null }).isEqualTo(left)
    }

    /** MediaStore renonce après « (31) », ou « (32) » sous Android 10 : la date prend la suite, au lieu d'un échec. */
    @Test
    fun onceEveryNumberIsTakenTheNameGetsTheDate() {
        val names = mutableListOf<String>()
        while (names.size <= NAMES && DATED !in names) names += publish("Contrat.pdf", PDF).name

        assertThat(names[31]).isEqualTo("Contrat (31).pdf")
        assertThat(names).contains(DATED)
    }

    /** Une image et un texte dans `Documents/` : les règles de MediaStore ne sont pas les mêmes d'un Android à l'autre. */
    @Test
    fun anImageAndATextLandThereToo() {
        assertThat(publish("Page 1.jpg", "image/jpeg").name).isEqualTo("Page 1.jpg")
        assertThat(publish("Texte.txt", "text/plain").name).isEqualTo("Texte.txt")

        assertThat(onDisk.names()).containsExactly("Page 1.jpg", "Texte.txt")
    }

    /** Finie ou non, elle part avec son fichier : Android 10 retire une ligne et garde le fichier. */
    @Test
    fun anOutputIsRemovedFromTheDiskFinishedOrNot() {
        val unfinished = draft("Coupé.pdf", PDF)
        val finished = draft("Contrat.pdf", PDF).also(Draft::finish)

        assertThat(finished.remove()).isTrue()
        assertThat(unfinished.remove()).isTrue()
        assertThat(onDisk.names()).isEmpty()
    }

    /** Morte avant de nommer, l'appli laisse une ligne en attente que le démarrage suivant retrouve et retire, elle seule. */
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    fun aRowLeftPendingIsRemovedAtTheNextStart() = runBlocking {
        val kept = publish("Fini.pdf", PDF)
        draft("Coupé.pdf", PDF)
        val interrupted = InterruptedPublications(context, Dispatchers.IO, newClaims(context))

        val leftovers = interrupted.survey()
        assertThat(leftovers.pendingRows).hasSize(1)
        interrupted.settle(leftovers)

        assertThat(interrupted.survey().pendingRows).isEmpty()
        assertThat(onDisk.names()).containsExactly("Fini.pdf")
        assertThat(bytesOf(kept.uri)).isEqualTo(BYTES)
        assertThat(pathOf(kept.uri)).isEqualTo("Documents/PDF Tech/$folder/")
    }

    @Test
    @SdkSuppress(maxSdkVersion = Build.VERSION_CODES.P)
    fun aWorkingFileLeftIsRemovedAtTheNextStart() = runBlocking {
        val kept = publish("Fini.pdf", PDF)
        draft("Coupé.pdf", PDF)
        val interrupted = InterruptedPublications(context, Dispatchers.IO, newClaims(context))

        interrupted.settle(interrupted.survey())

        assertThat(onDisk.names()).containsExactly("Fini.pdf")
        assertThat(bytesOf(kept.uri)).isEqualTo(BYTES)
    }

    private fun draft(name: String, mimeType: String): Draft {
        val target = PublishTargets(context, newClaims(context), suspended = {}) { NOW }
            .open(Destination.AppFolder(folder), 1, CancellationSignal())
        return target.create(name, mimeType).also {
            drafts += it
            it.write(source)
        }
    }

    private fun publish(name: String, mimeType: String): PublishedFile = draft(name, mimeType).finish()

    private fun bytesOf(uri: Uri): ByteArray = checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun pathOf(uri: Uri): String? =
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private companion object {
        const val PDF = "application/pdf"
        const val NAMES = 33
        const val DATED = "Contrat 2026-12-26 17-05-03.pdf"
        val BYTES = ByteArray(200_000) { it.toByte() }
        val NOW: LocalDateTime = LocalDateTime.of(2026, 12, 26, 17, 5, 3)
    }
}
