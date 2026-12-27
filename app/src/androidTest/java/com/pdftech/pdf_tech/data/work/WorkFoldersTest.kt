package com.pdftech.pdf_tech.data.work

import android.content.Context
import android.system.Os
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.File

/**
 * Les espaces de travail (R-21 ; D-063, B3), sur de vrais dossiers. Le temps est celui du test : l'effacement et sa
 * reprise se jouent à l'instant voulu.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WorkFoldersTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val root = WorkspaceRef.rootIn(context)
    private val gate = StartupGate()

    @After
    fun clean() {
        Os.chmod(root.path, WRITABLE)
        root.listFiles()?.forEach { it.deleteRecursively() }
    }

    @Test
    fun eachLeaseIsAnEmptyFolderOfItsOwnThatItsClosingErases() = runTest {
        gate.open()
        val folders = folders()

        val first = folders.lease()
        val second = folders.lease()
        assertThat(first.workspace).isNotEqualTo(second.workspace)
        assertThat(directoryOf(first).list()).isEmpty()
        File(directoryOf(first), "input").apply { mkdir() }.resolve("copie.pdf").writeText("x")

        first.close()
        first.close()
        runCurrent()

        assertThat(directoryOf(first).exists()).isFalse()
        assertThat(directoryOf(second).isDirectory).isTrue()
    }

    /** Une tâche abandonnée écrit encore : l'effacement échoue, et se refait une fois qu'elle ne le peut plus. */
    @Test
    fun aFolderThatCouldNotBeErasedIsErasedOnceTheJobMustHaveEnded() = runTest {
        gate.open()
        val lease = folders().lease()

        // Rien ne s'efface d'un dossier où l'on n'écrit pas : la première tentative échoue à coup sûr.
        Os.chmod(root.path, READ_ONLY)
        lease.close()
        runCurrent()
        assertThat(directoryOf(lease).exists()).isTrue()
        Os.chmod(root.path, WRITABLE)

        advanceTimeBy(BUSY_MILLIS)
        assertThat(directoryOf(lease).exists()).isTrue()
        runCurrent()
        assertThat(directoryOf(lease).exists()).isFalse()
    }

    /** Aucun espace ne naît avant la fin de la purge, qui l'emporterait. */
    @Test
    fun aLeaseWaitsForTheStartupGate() = runTest {
        val folders = folders()

        val lease = async { folders.lease() }
        runCurrent()
        assertThat(lease.isCompleted).isFalse()

        gate.open()
        assertThat(directoryOf(lease.await()).isDirectory).isTrue()
    }

    @Test
    fun thePurgeErasesEveryFolderADeathLeft() = runTest {
        val left = File(root, "reste/scratch").apply { mkdirs() }
        File(left, "PDFBox1.tmp").writeText("x")
        File(root, "fichier").writeText("x")

        folders().purge()

        assertThat(root.list()).isEmpty()
    }

    private fun TestScope.folders() =
        WorkFolders(context, gate, StandardTestDispatcher(testScheduler), backgroundScope, BUSY_MILLIS)

    private fun directoryOf(lease: WorkLease) = lease.workspace.directoryIn(context)

    private companion object {
        const val BUSY_MILLIS = 17_000L
        const val WRITABLE = 448 // 0700
        const val READ_ONLY = 320 // 0500
    }
}
