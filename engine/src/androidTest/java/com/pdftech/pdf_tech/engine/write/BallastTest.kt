package com.pdftech.pdf_tech.engine.write

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Le lest des tests de la place ([Ballast]), éprouvé : le disque qu'il remplit le reste, quoi qu'Android rende de son
 * côté pendant le test. Émulateurs seulement, comme le lest.
 */
class BallastTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val given = File(context.noBackupFilesDir, "rendu-${UUID.randomUUID()}")
    private val regained = File(context.noBackupFilesDir, "regagne-${UUID.randomUUID()}")

    @After
    fun tearDown() {
        given.delete()
        regained.delete()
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

    private companion object {
        const val GIVEN_BYTES = 4 shl 20
    }
}
