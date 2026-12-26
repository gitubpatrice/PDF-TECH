package com.pdftech.pdf_tech.engine.write

import android.os.storage.StorageManager
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Le lest des tests de la place ([Ballast]), éprouvé : le disque qu'il remplit le reste, et la place qu'il laisse ne grandit
 * pas, quoi qu'Android rende de son côté pendant le test. Émulateurs seulement, comme le lest.
 */
class BallastTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val given = File(context.noBackupFilesDir, "rendu-${UUID.randomUUID()}")
    private val regained = File(context.noBackupFilesDir, "regagne-${UUID.randomUUID()}")
    private val cached = File(context.cacheDir, "cache-${UUID.randomUUID()}")

    @After
    fun tearDown() {
        given.delete()
        regained.delete()
        cached.delete()
    }

    /**
     * La place rendue une fois le disque plein (ici, un fichier écrit avant et effacé après, comme une autre appli
     * efface les siens), [Ballast.keepFull] la reprend : il n'en reste pas la moitié à prendre.
     */
    @Test
    fun aDiskKeptFullTakesBackTheRoomGivenBack() {
        assumeTrue("disque rempli sur un émulateur seulement", onEmulator())
        given.writeBytes(ByteArray(GIVEN_BYTES))

        Ballast(context).use { ballast ->
            ballast.fill()
            check(given.delete()) { "la place n'a pas été rendue" }
            ballast.keepFull()
            fillDisk(regained)
        }

        assertThat(regained.length()).isLessThan(GIVEN_BYTES / 2L)
    }

    /** Les caches qu'Android vide une fois le lest posé ne rendent pas de place : il n'en restait plus. */
    @Test
    fun aBallastLeavesNoCacheForAndroidToEmpty() {
        assumeTrue("lest sur un émulateur seulement", onEmulator())
        cached.writeBytes(ByteArray(CACHED_BYTES))

        Ballast(context).use { ballast ->
            ballast.leave(LEFT_BYTES)
            emptyCaches()

            assertThat(allocatableBytes()).isLessThan(LEFT_BYTES + CACHED_BYTES / 2)
        }
    }

    private fun allocatableBytes(): Long = context.getSystemService(StorageManager::class.java)
        .run { getAllocatableBytes(getUuidForPath(context.noBackupFilesDir)) }

    private companion object {
        const val GIVEN_BYTES = 4 shl 20
        const val CACHED_BYTES = 32 shl 20
        const val LEFT_BYTES = 16L shl 20
    }
}
