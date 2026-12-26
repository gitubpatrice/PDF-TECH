package com.pdftech.pdf_tech.engine.write

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * La copie réécrite d'une session, sans nom sur le disque (D-062, B.5.3, point 5), sous Android : son nom effacé avant
 * le premier octet, deux ouvertures du même fichier dont une en lecture seule, aucun lien suivi.
 */
class ViewCopyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** Hors du cache, comme les espaces de l'appli (D-058). */
    private val root = File(context.noBackupFilesDir, "view-copy")
    private val directory = File(root, SPACE)
    private val view = File(directory, Workspace.VIEW)

    /** Ce qu'un lien désignerait : hors de l'espace. */
    private val elsewhere = File(root, "ailleurs")

    @Before
    fun freshSpace() {
        root.deleteRecursively()
        check(directory.mkdirs() && elsewhere.mkdirs())
    }

    @After
    fun noSpaceLeft() {
        root.deleteRecursively()
    }

    @Test
    fun aCopyHasNoNameBeforeItsFirstByteAndItsTwoDescriptorsReachTheSameFile() {
        workspace().viewCopy().use { copy ->
            // Avant tout octet : plus aucun nom dans `view/`, et le fichier ouvert se dit effacé.
            assertThat(view.list()).isEmpty()
            assertThat(Os.readlink("/proc/self/fd/${copy.reader.fd}")).endsWith(" (deleted)")

            ParcelFileDescriptor.AutoCloseOutputStream(copy.writer).use { it.write(CONTENT) }
            val read = FileInputStream(copy.reader.fileDescriptor).readBytes()

            assertThat(read).isEqualTo(CONTENT)
        }
    }

    @Test
    fun theDescriptorGivenToPdfRendererIsReadOnly() {
        workspace().viewCopy().use { copy ->
            val refused = assertThrows(ErrnoException::class.java) {
                Os.write(copy.reader.fileDescriptor, CONTENT, 0, CONTENT.size)
            }

            assertThat(refused.errno).isEqualTo(OsConstants.EBADF)
        }
    }

    @Test
    fun aLinkInPlaceOfTheCopyIsNotFollowedAndNothingIsWrittenWhereItPoints() {
        check(view.mkdir())
        val target = File(elsewhere, "cible").apply { writeBytes(CONTENT) }
        Os.symlink(target.path, File(view, "copie").path)

        assertThrows(IOException::class.java) { ViewCopy.createIn(view) }

        assertThat(target.readBytes()).isEqualTo(CONTENT)
    }

    @Test
    fun whatACrashLeftInViewIsClearedWithoutFollowingItsLinksAndTheCopyIsMade() {
        check(view.mkdir())
        File(view, "copie").writeBytes(CONTENT)
        val target = File(elsewhere, "cible").apply { writeBytes(CONTENT) }
        Os.symlink(target.path, File(view, "lien").path)

        workspace().viewCopy().use { assertThat(view.list()).isEmpty() }

        assertThat(target.readBytes()).isEqualTo(CONTENT)
    }

    @Test
    fun aViewThatIsALinkIsRefusedAndNothingIsCreatedWhereItPoints() {
        Os.symlink(elsewhere.path, view.path)

        assertThrows(IOException::class.java) { workspace().viewCopy() }

        assertThat(elsewhere.list()).isEmpty()
    }

    private fun workspace(): Workspace = Workspaces(root, DiskSpace.of(context)).resolve(WorkspaceRef(SPACE))

    private companion object {
        const val SPACE = "espace"
        val CONTENT = "copie en clair".toByteArray()
    }
}
