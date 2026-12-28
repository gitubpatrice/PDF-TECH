package com.pdftech.pdf_tech.data.outputs

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

/** Un dossier écrit par ses fichiers (D-063, E3) : la voie d'Android 8 et 9, sur un dossier de l'appli, donc partout. */
class SharedFolderTargetTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val folder = File(context.cacheDir, "publications/dossier")
    private val source = File(context.cacheDir, "source.pdf")
    private val announced = mutableListOf<File>()
    private val target = SharedFolderTarget(folder, CancellationSignal(), { NOW }, Uri::fromFile, announced::add)

    @Before
    fun prepare() {
        folder.parentFile?.deleteRecursively()
        source.writeBytes(BYTES)
    }

    @After
    fun clean() {
        folder.parentFile?.deleteRecursively()
        source.delete()
    }

    @Test
    fun aFileIsHiddenUntilItIsWholeThenTakesItsName() {
        val draft = target.create("Contrat.pdf", PDF)
        draft.write(source)
        assertThat(names().single()).matches("\\.Contrat\\.pdf\\.[0-9a-f]{16}\\.part")

        val published = draft.finish()

        assertThat(published.name).isEqualTo("Contrat.pdf")
        assertThat(names()).containsExactly("Contrat.pdf")
        assertThat(File(folder, "Contrat.pdf").readBytes()).isEqualTo(BYTES)
        assertThat(announced).containsExactly(File(folder, "Contrat.pdf"))
    }

    /** Le renommage d'Android écrase sans le dire : un fichier du même nom doit rester, même apparu en route. */
    @Test
    fun aFileOfTheSameNameIsNeverOverwritten() {
        val draft = target.create("Contrat.pdf", PDF)
        draft.write(source)
        File(folder, "Contrat.pdf").writeText("à l'utilisateur")
        File(folder, "Contrat (1).pdf").writeText("aussi")

        assertThat(draft.finish().name).isEqualTo("Contrat (2).pdf")

        assertThat(File(folder, "Contrat.pdf").readText()).isEqualTo("à l'utilisateur")
        assertThat(File(folder, "Contrat (1).pdf").readText()).isEqualTo("aussi")
        assertThat(File(folder, "Contrat (2).pdf").readBytes()).isEqualTo(BYTES)
    }

    @Test
    fun onceEveryNumberIsTakenTheNameGetsTheDateThenNoneIsLeft() {
        val published = List(NAMES) { target.create("Contrat.pdf", PDF).finish().name }
        val tooMany = target.create("Contrat.pdf", PDF)

        assertThat(published[31]).isEqualTo("Contrat (31).pdf")
        assertThat(published.last()).isEqualTo("Contrat 2026-12-26 17-05-03.pdf")
        val refusal = runCatching { tooMany.finish() }.exceptionOrNull()
        assertThat(problemOf(checkNotNull(refusal))).isEqualTo(PublishProblem.NameRefused)
    }

    @Test
    fun anOutputIsRemovedFinishedOrNot() {
        val unfinished = target.create("a.pdf", PDF)
        val finished = target.create("b.pdf", PDF).apply {
            write(source)
            finish()
        }

        assertThat(unfinished.remove()).isTrue()
        assertThat(finished.remove()).isTrue()
        assertThat(names()).isEmpty()
    }

    /** L'appli morte entre la réservation du nom et le renommage laisse un fichier de travail et un fichier vide. */
    @Test
    fun whatADeathLeftIsFoundAndRemovedButNothingThatHoldsAnything() {
        target.create("Contrat.pdf", PDF)
        File(folder, "Contrat.pdf").writeText("à l'utilisateur")
        File(folder, "Contrat (1).pdf").createNewFile()
        File(folder, "Autre.pdf").createNewFile()
        File(folder, ".Contrat.pdf.part").writeText("pas à nous")

        val left = SharedFolderTarget.workingFiles(checkNotNull(folder.parentFile))
        assertThat(left).hasSize(1)
        left.forEach { SharedFolderTarget.discard(it, NOW) }

        assertThat(names()).containsExactly("Contrat.pdf", "Autre.pdf", ".Contrat.pdf.part")
    }

    /** L'échec dit ce qu'il est par son `errno`, que le dossier existe ou reste à créer. */
    @Test
    fun aFolderThatCannotBeWrittenIsAnAccessLost() {
        for (path in listOf("/data/system", "/data/system/nouveau/dossier")) {
            val forbidden = SharedFolderTarget(File(path), CancellationSignal(), { NOW }, Uri::fromFile, {})

            val failure = runCatching { forbidden.create("a.pdf", PDF) }.exceptionOrNull()

            assertWithMessage(path).that(problemOf(checkNotNull(failure))).isEqualTo(PublishProblem.AccessLost)
        }
    }

    private fun names(): List<String> = folder.list().orEmpty().toList()

    private companion object {
        const val PDF = "application/pdf"
        const val NAMES = 33
        val BYTES = ByteArray(200_000) { it.toByte() }
        val NOW: LocalDateTime = LocalDateTime.of(2026, 12, 26, 17, 5, 3)
    }
}
