package com.pdftech.pdf_tech.engine.write

import android.os.storage.StorageManager
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.document.DiskFullException
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

/**
 * La place selon Android (D-058, D-059), sur un vrai `StorageManager` : une place qu'il ne donne pas est un disque
 * plein, qu'il s'agisse de la libérer ou de la réserver à un fichier ; et les espaces de travail vivent hors du cache,
 * qu'il viderait. Les demandes de place ne tournent que sur un émulateur ([onEmulator]) : Android y vide au besoin les
 * caches des autres applis, ce qu'un téléphone ne doit pas subir pour un test.
 */
class AndroidDiskSpaceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val space = AndroidDiskSpace(context.getSystemService(StorageManager::class.java))
    private val reserved = File(context.noBackupFilesDir, "reserve-${UUID.randomUUID()}")

    @After
    fun tearDown() {
        reserved.delete()
    }

    /** Plus que tout disque : Android le refuse avant d'avoir rien vidé (AOSP, `StorageManagerService.allocateBytes`). */
    @Test
    fun roomAndroidDoesNotFreeIsAFullDisk() {
        assumeTrue("demande de place sur un émulateur seulement", onEmulator())

        assertThrows(DiskFullException::class.java) { space.free(context.noBackupFilesDir, MORE_THAN_ANY_DISK) }
    }

    @Test
    fun roomAndroidDoesNotReserveIsAFullDiskAndTheFileStaysEmpty() {
        assumeTrue("demande de place sur un émulateur seulement", onEmulator())

        RandomAccessFile(reserved, "rw").use { file ->
            assertThrows(DiskFullException::class.java) { space.reserve(file.fd, MORE_THAN_ANY_DISK) }
        }

        assertThat(reserved.length()).isEqualTo(0)
    }

    /** Android vide les caches quand la place manque, et à chaque demande de place, la nôtre comprise (D-058). */
    @Test
    fun theWorkspacesLiveOutsideTheCacheAndroidEmpties() {
        assertThat(Workspaces.rootIn(context).parentFile).isEqualTo(context.noBackupFilesDir)
    }

    private companion object {
        const val MORE_THAN_ANY_DISK = 1L shl 50
    }
}
