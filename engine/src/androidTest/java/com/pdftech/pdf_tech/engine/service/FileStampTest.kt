package com.pdftech.pdf_tech.engine.service

import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.UUID

/**
 * Ce qu'une session tient pour un original changé ([SessionInput.Readable.hasChanged] ; D-062, « Précisions de C », C.1,
 * point 4), sur le vrai noyau : sa taille, sa date, la fraction de seconde là où Android la donne, et un état qui ne se
 * lit plus ; ni une lecture, ni un autre fichier mis à sa place, ni le temps qui passe, là où une appli ou le système
 * répond pour le fichier : un faux changement perdrait la session à chaque réouverture.
 */
class FileStampTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val original = File(context.cacheDir, "original-${UUID.randomUUID()}")
    private lateinit var descriptor: ParcelFileDescriptor
    private lateinit var read: SessionInput.Readable

    @Before
    fun openOriginal() {
        original.writeBytes(ByteArray(SIZE))
        dated(DATE)
        descriptor = ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_ONLY)
        read = readableOf(descriptor)
    }

    @After
    fun deleteOriginal() {
        descriptor.close()
        original.delete()
    }

    @Test
    fun aFileOnlyReadHasNotChanged() {
        assertThat(original.readBytes()).hasLength(SIZE)

        assertThat(read.hasChanged).isFalse()
    }

    /** Plus long, sa date remise : la taille seule le dit. */
    @Test
    fun aFileOfAnotherSizeHasChanged() {
        original.appendBytes(ByteArray(1))
        dated(DATE)

        assertThat(read.hasChanged).isTrue()
    }

    /** Réécrit à la même taille : la date seule le dit. */
    @Test
    fun aFileOfAnotherDateHasChanged() {
        dated(DATE.plusSeconds(1))

        assertThat(read.hasChanged).isTrue()
    }

    /** Réécrit dans la même seconde : Android ne donne la fraction qu'à partir de l'API 27. */
    @Test
    fun aFileRewrittenWithinTheSecondHasChangedWhereAndroidTellsTheFraction() {
        dated(DATE.plusMillis(1))

        assertThat(read.hasChanged).isEqualTo(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1)
    }

    /** Un autre fichier renommé à sa place : le descripteur tient l'ancien, entier. */
    @Test
    fun aFileReplacedByAnotherHasNotChanged() {
        val other = File(context.cacheDir, "${original.name}-neuf").apply { writeBytes(ByteArray(2 * SIZE)) }

        assertThat(other.renameTo(original)).isTrue()

        assertThat(original.length()).isEqualTo(2L * SIZE)
        assertThat(read.hasChanged).isFalse()
    }

    /** Un état qui ne se lit plus (ici, un descripteur fermé) vaut un changement : plus rien ne se vérifie. */
    @Test
    fun aFileWhoseStateIsNoLongerReadCountsAsChanged() {
        descriptor.close()

        assertThat(read.hasChanged).isTrue()
    }

    /** Un descripteur qu'une appli relaie, comme un fournisseur en ligne : son état ne bouge pas de lui-même. */
    @Test
    fun aRelayedFileDoesNotChangeByItself() {
        val relay = HandlerThread("relais").apply { start() }
        val bytes = object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = SIZE.toLong()

            override fun onRead(offset: Long, size: Int, data: ByteArray): Int = minOf(size.toLong(), SIZE - offset).toInt()

            override fun onRelease() = Unit
        }
        try {
            context.getSystemService(StorageManager::class.java)
                .openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, bytes, Handler(relay.looper))
                .use(::assertUnchangedWithTime)
        } finally {
            relay.quitSafely()
        }
    }

    /** Un fichier de Téléchargements, que le système sert lui-même à partir d'Android 11 : de même ; réécrit, il change. */
    @Test
    fun aFileOfTheDownloadsChangesOnlyWhenRewritten() {
        assumeTrue("Téléchargements sans permission à partir d'Android 11", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        // DEPRECATION : le dossier par son chemin, comme un fichier que le système sert ; `MediaStore` n'y ajouterait rien.
        @Suppress("DEPRECATION")
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val file = File(downloads, "${original.name}.pdf")
        try {
            file.writeBytes(ByteArray(SIZE))
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { opened ->
                val downloaded = assertUnchangedWithTime(opened)

                file.writeBytes(ByteArray(SIZE))
                assertThat(downloaded.hasChanged).isTrue()
            }
        } finally {
            file.delete()
        }
    }

    /** [file], lu, puis relu après [KEPT_MILLIS], n'a pas changé. */
    private fun assertUnchangedWithTime(file: ParcelFileDescriptor): SessionInput.Readable {
        val readable = readableOf(file)
        assertThat(Os.pread(file.fileDescriptor, ByteArray(SIZE), 0, SIZE, 0)).isEqualTo(SIZE)

        Thread.sleep(KEPT_MILLIS)

        assertThat(readable.hasChanged).isFalse()
        return readable
    }

    private fun readableOf(file: ParcelFileDescriptor) = SessionInput.Readable(file, FileStamp.of(file))

    private fun dated(date: Instant) {
        Files.setLastModifiedTime(original.toPath(), FileTime.from(date))
    }

    private companion object {
        const val SIZE = 100

        /** Au-delà des dix secondes où le noyau garde l'état que lui a donné qui répond pour un fichier (AOSP, libappfuse). */
        const val KEPT_MILLIS = 11_000L
        val DATE: Instant = Instant.parse("2026-01-02T03:04:05Z")
    }
}
