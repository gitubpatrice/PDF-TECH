package com.pdftech.pdf_tech.engine.write

import android.os.storage.StorageManager
import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.DiskFullException
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileDescriptor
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
        assertThat(WorkspaceRef.rootIn(context).parentFile).isEqualTo(context.noBackupFilesDir)
    }

    /**
     * Le chemin rapide sur le vrai noyau (D-061, E3.5) : sur un disque qui a la place, une réservation s'alloue au
     * fichier sans Android, à sa taille ; et la place sûre ne dépasse pas le compte d'Android. Un mébioctet, rendu
     * aussitôt : sans effet sur un téléphone.
     */
    @Test
    fun withRoomAReservationIsAllocatedByTheKernelAloneBelowWhatAndroidCounts() {
        val disk = context.noBackupFilesDir
        assumeTrue("disque sans la marge", KernelVolume.usableBytes(disk) > QuickDiskSpace.MARGIN_BYTES + 2 * BYTES)
        val quick = QuickDiskSpace(Unasked, KernelVolume)

        RandomAccessFile(reserved, "rw").use { file ->
            quick.reserve(file.fd, BYTES)
            assertThat(Os.fstat(file.fd).st_blocks * BLOCK_BYTES).isAtLeast(BYTES)
        }

        assertThat(reserved.length()).isEqualTo(BYTES)
        assertThat(quick.allocatableBytes(disk, BYTES)).isAtMost(space.allocatableBytes(disk, BYTES))
    }

    /** Android, qu'on ne doit pas appeler. */
    private object Unasked : DiskSpace {
        override fun allocatableBytes(directory: File, wanted: Long): Long = throw AssertionError("Android appelé")

        override fun free(directory: File, bytes: Long) = throw AssertionError("Android appelé")

        override fun reserve(file: FileDescriptor, bytes: Long) = throw AssertionError("Android appelé")
    }

    private companion object {
        const val BYTES = 1L shl 20

        /** L'unité de `st_blocks` (POSIX). */
        const val BLOCK_BYTES = 512L
    }
}
