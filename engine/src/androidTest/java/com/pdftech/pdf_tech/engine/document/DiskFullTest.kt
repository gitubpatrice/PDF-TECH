package com.pdftech.pdf_tech.engine.document

import android.system.ErrnoException
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.write.Ballast
import com.pdftech.pdf_tech.engine.write.onEmulator
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * Le classement du disque plein (D-057, docs/03-ARCHITECTURE.md §7), sur de vraies `ErrnoException` : sous la JVM, les
 * constantes d'`OsConstants` valent toutes zéro, et ce test n'y prouverait rien.
 */
class DiskFullTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** `ENOSPC` ou `EDQUOT`, où que ce soit dans la chaîne des causes, ou le filet ([DiskFullException]). */
    @Test
    fun theErrnoOfAFullDiskAnywhereInTheChainMeansTheDiskIsFull() {
        for (errno in listOf(OsConstants.ENOSPC, OsConstants.EDQUOT)) {
            val write = ErrnoException("write", errno)
            assertThat(IOException(write).meansDiskFull()).isTrue()
            assertThat(RuntimeException(IOException("PdfBox", IOException(write))).meansDiskFull()).isTrue()
        }
        assertThat(DiskFullException(IOException("analyse")).meansDiskFull()).isTrue()
        assertThat(IOException("enveloppe", DiskFullException(IOException("analyse"))).meansDiskFull()).isTrue()
    }

    @Test
    fun anyOtherErrorDoesNot() {
        for (errno in listOf(OsConstants.EIO, OsConstants.EACCES, OsConstants.ENOENT, OsConstants.EROFS)) {
            assertThat(IOException(ErrnoException("write", errno)).meansDiskFull()).isFalse()
        }
        assertThat(IOException("Error: Header doesn't contain versioninfo").meansDiskFull()).isFalse()
        assertThat(IllegalStateException().meansDiskFull()).isFalse()
    }

    /** Une lecture qui suivrait la boucle ne finirait pas : le délai la fait échouer. */
    @Test(timeout = LOOP_TIMEOUT_MILLIS)
    fun aChainOfCausesThatLoopsIsReadOnce() {
        val first = IOException("première")
        val second = IOException("seconde", first)
        first.initCause(second)

        assertThat(first.meansDiskFull()).isFalse()
    }

    /** Le filet ne dit plein ni un disque qui a de la place, ni un dossier qui ne se lit pas. */
    @Test
    fun aDiskWithRoomOrThatDoesNotReadIsNotNearlyFull() {
        assertThat(diskNearlyFull(context.noBackupFilesDir)).isFalse()
        assertThat(diskNearlyFull(File(context.noBackupFilesDir, "absent/encore"))).isFalse()
    }

    @Test
    fun aDiskFilledToItsLastBlockIsNearlyFull() {
        assumeTrue("disque rempli sur un émulateur seulement", onEmulator())

        Ballast(context).use { ballast ->
            ballast.fill()

            assertThat(diskNearlyFull(context.noBackupFilesDir)).isTrue()
        }
    }

    private companion object {
        const val LOOP_TIMEOUT_MILLIS = 5_000L
    }
}
