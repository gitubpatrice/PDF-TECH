package com.pdftech.pdf_tech.engine.job

import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.write.AndroidDiskSpace
import com.pdftech.pdf_tech.engine.write.Ballast
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.Workspaces
import com.pdftech.pdf_tech.engine.write.onEmulator
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import kotlin.random.Random

/**
 * La copie de l'entrée et la place du disque (R-20, D-057) : la copie d'un plan plus récent prend la place de celle
 * qu'elle remplace. Sans quoi un document qui tient serait refusé, faute d'une place qu'il occupe déjà. Le lest ne
 * tourne que sur un émulateur ([onEmulator]).
 */
class InputCopyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.noBackupFilesDir, "copie-${UUID.randomUUID()}")
    private val ref = WorkspaceRef("demande")
    private val document = File(context.noBackupFilesDir, "grand-${UUID.randomUUID()}.pdf")

    @After
    fun tearDown() {
        root.deleteRecursively()
        document.delete()
    }

    @Test
    fun aNewCopyTakesTheRoomOfTheCopyItReplaces() {
        assumeTrue("lest sur un émulateur seulement", onEmulator())
        document.writeBytes(Random(SEED).nextBytes(LARGE_BYTES))
        File(root, ref.name).mkdirs()
        val workspace = Workspaces(root, AndroidDiskSpace(context.getSystemService(StorageManager::class.java))).resolve(ref)
        assertThat(copied(workspace)).isTrue()

        Ballast(context).use { ballast ->
            // La copie précédente occupe LARGE_BYTES : la nouvelle ne tient que si elle en reprend la place.
            ballast.leave(LARGE_BYTES / 2L)

            assertThat(copied(workspace)).isTrue()
        }
    }

    /** Vrai si [document] a été copié dans [workspace] ; faux s'il n'a pas eu la place. */
    private fun copied(workspace: Workspace): Boolean =
        ParcelFileDescriptor.open(document, ParcelFileDescriptor.MODE_READ_ONLY).use { source ->
            when (val copying = InputCopy.copy(source, workspace) {}) {
                is Copying.Copied -> true.also { copying.input.channel.close() }
                is Copying.NoRoom -> false
            }
        }

    private companion object {
        const val LARGE_BYTES = 16 * 1024 * 1024
        const val SEED = 20_261_210
    }
}
