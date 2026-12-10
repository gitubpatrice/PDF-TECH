package com.pdftech.pdf_tech.engine.document

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.EOFException
import java.io.File

/**
 * La mémoire de travail surveillée (D-059) : un tampon qui manque de place le dit en [DiskFullException], et le manque
 * reste noté pour [WatchedScratch.checkRoom], même si l'erreur a été avalée. Tout en fichier (rien en mémoire), pour que
 * le plafond porte sur ce que PdfBox écrit sur le disque. Le disque plein (`ENOSPC`) ne se fabrique pas sous la JVM, où
 * les constantes d'`OsConstants` valent zéro : `DocumentOpenerTest` et `SpaceTest` le prouvent sur l'appareil.
 */
class WatchedScratchTest {

    @TempDir
    lateinit var folder: File

    /** PdfBox avale l'erreur dans un flux d'objets : le manque reste noté, et [WatchedScratch.checkRoom] le relève. */
    @Test
    fun `a buffer that outgrows the ceiling is a full disk, and stays noted once the error is swallowed`() {
        watched(overflowBytes = CEILING_BYTES).use { scratch ->
            val buffer = scratch.createBuffer()

            assertThrows<DiskFullException> { buffer.write(ByteArray(BEYOND_CEILING_BYTES)) }

            assertThrows<DiskFullException> { scratch.checkRoom() }
        }
    }

    /** Sans aucune place, le premier tampon même ne se crée pas, et c'est un disque plein. */
    @Test
    fun `with no room at all the first buffer is a full disk`() {
        watched(overflowBytes = 0).use { scratch ->
            assertThrows<DiskFullException> { scratch.createBuffer() }

            assertThrows<DiskFullException> { scratch.checkRoom() }
        }
    }

    @Test
    fun `a buffer within its ceiling notes nothing`() {
        watched(overflowBytes = CEILING_BYTES).use { scratch ->
            scratch.createBuffer().write(ByteArray(WITHIN_CEILING_BYTES))

            assertDoesNotThrow { scratch.checkRoom() }
        }
    }

    /** Une erreur qui n'est pas un manque de place sort telle quelle, sans rien noter. */
    @Test
    fun `an error that is not a lack of room passes through unnoted`() {
        watched(overflowBytes = CEILING_BYTES).use { scratch ->
            val buffer = scratch.createBuffer()

            assertThrows<EOFException> { buffer.seek(WITHIN_CEILING_BYTES.toLong()) }

            assertDoesNotThrow { scratch.checkRoom() }
        }
    }

    private fun watched(overflowBytes: Long) =
        WatchedScratch(PdfMemory(TestOpenings.scratchIn(folder), overflowBytes, mainMemoryBytes = 0))

    private companion object {
        /** Seize pages : PdfBox allonge son fichier de seize pages à la fois, et le plafond se lit à cette échelle. */
        const val CEILING_BYTES = 64L * 1024
        const val WITHIN_CEILING_BYTES = 16 * 1024
        const val BEYOND_CEILING_BYTES = 1024 * 1024
    }
}
