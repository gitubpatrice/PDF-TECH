package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.Refusal
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * La mémoire de travail surveillée (D-059, D-060 décision 4) : un tampon qui manque de place le dit en
 * [DiskFullException], un tampon qui dépasse le plafond relatif de son document en [TooLargeException], et le manque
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

    /**
     * Le plafond relatif du document borne avant la place : l'atteindre est un refus, `TooLarge(WORKING_BYTES)`, jamais
     * un disque plein (D-060, décision 4) ; noté de même, et relevé tel quel même avalé.
     */
    @Test
    fun `a buffer that outgrows the ceiling of its document is a refusal, and stays noted once the error is swallowed`() {
        watched(overflowBytes = ROOMY_BYTES, ceiling = CEILING_BYTES).use { scratch ->
            val buffer = scratch.createBuffer()

            val raised = assertThrows<TooLargeException> { buffer.write(ByteArray(BEYOND_CEILING_BYTES)) }
            val noted = assertThrows<TooLargeException> { scratch.checkRoom() }

            assertThat(raised.exceeded).isEqualTo(Refusal.TooLarge(LimitKind.WORKING_BYTES, CEILING_BYTES))
            assertThat(noted.exceeded).isEqualTo(raised.exceeded)
            assertThat(raised.meansDiskFull()).isFalse()
        }
    }

    /** À égalité, le plafond du document borne : il demande au moins cela, quelle que soit la place. */
    @Test
    fun `a ceiling equal to the room binds`() {
        watched(overflowBytes = CEILING_BYTES, ceiling = CEILING_BYTES).use { scratch ->
            assertThrows<TooLargeException> { scratch.createBuffer().write(ByteArray(BEYOND_CEILING_BYTES)) }
        }
    }

    /** Une place plus petite que le plafond du document borne d'abord : c'est un disque plein. */
    @Test
    fun `a room smaller than the ceiling of the document is a full disk`() {
        watched(overflowBytes = CEILING_BYTES, ceiling = CEILING_BYTES + 1).use { scratch ->
            assertThrows<DiskFullException> { scratch.createBuffer().write(ByteArray(BEYOND_CEILING_BYTES)) }

            assertThrows<DiskFullException> { scratch.checkRoom() }
        }
    }

    /** PdfBox laisse ouverts bien des tampons d'un contenu lu : cent opérations tiennent où une seule tiendrait. */
    @Test
    fun `an operation gives back the buffers it left open`() {
        watched(overflowBytes = CEILING_BYTES).use { scratch ->
            repeat(100) {
                scratch.operation { scratch.createBuffer().write(ByteArray(WITHIN_CEILING_BYTES)) }
            }

            assertDoesNotThrow { scratch.checkRoom() }
        }
    }

    /** Ceux d'avant elle, de l'ouverture ou de l'opération qui la contient, restent ouverts. */
    @Test
    fun `an operation leaves the buffers opened before it`() {
        watched(overflowBytes = CEILING_BYTES).use { scratch ->
            val ofTheOpening = scratch.createBuffer()

            scratch.operation {
                val ofTheOuter = scratch.createBuffer()
                val ofTheInner = scratch.operation { scratch.createBuffer() }

                assertThat(ofTheInner.isClosed).isTrue()
                assertThat(ofTheOuter.isClosed).isFalse()
            }

            assertThat(ofTheOpening.isClosed).isFalse()
        }
    }

    /**
     * PdfBox l'avale sous un `Do` : relevé jusqu'à la fin de la première opération, puis oublié. C'est un dépassement même
     * quand c'est la place qui borne : ses tampons rendus, l'opération suivante peut tenir.
     */
    @Test
    fun `a ceiling reached during an operation is a refusal noted until the outermost one ends`() {
        listOf(watched(ROOMY_BYTES, ceiling = CEILING_BYTES), watched(CEILING_BYTES)).forEach { watched ->
            watched.use { scratch ->
                scratch.operation {
                    scratch.operation { overflow(scratch) }
                    assertThrows<TooLargeException> { scratch.checkRoom() }
                }

                assertDoesNotThrow { scratch.checkRoom() }
            }
        }
    }

    /** Une cause hors du document : elle l'emporte sur un dépassement déjà noté, et reste après l'opération. */
    @Test
    fun `a full disk replaces a ceiling reached before it, and outlives the operation`() {
        watched(ROOMY_BYTES, ceiling = CEILING_BYTES).use { scratch ->
            scratch.operation {
                scratch.operation { overflow(scratch) }
                assertThrows<DiskFullException> { scratch.createBuffer(FullDisk) }
                assertThrows<DiskFullException> { scratch.checkRoom() }
            }

            assertThrows<DiskFullException> { scratch.checkRoom() }
        }
    }

    /** PdfBox décode un flux d'un seul bloc : seule l'écriture du tampon peut l'arrêter. */
    @Test
    fun `every write reads the checkpoint`() {
        var calls = 0
        watched(overflowBytes = CEILING_BYTES) { calls++ }.use { scratch ->
            val buffer = scratch.createBuffer()

            buffer.write(0)
            buffer.write(ByteArray(2))
            buffer.write(ByteArray(2), 0, 1)
        }

        assertThat(calls).isEqualTo(3)
    }

    /** Dépasse le plafond de [scratch], et avale l'erreur comme PdfBox. */
    private fun overflow(scratch: WatchedScratch) {
        assertThrows<TooLargeException> { scratch.createBuffer().write(ByteArray(BEYOND_CEILING_BYTES)) }
    }

    /** La source d'un tampon, dont la lecture dit le disque plein, qui ne se fabrique pas autrement sous la JVM. */
    private object FullDisk : InputStream() {
        override fun read(): Int = throw DiskFullException(IOException("plus de place"))
    }

    private fun watched(
        overflowBytes: Long,
        ceiling: Long = Long.MAX_VALUE,
        checkpoint: () -> Unit = {},
    ) = WatchedScratch(
        PdfMemory(
            TestOpenings.scratchIn(folder),
            overflowBytes,
            Limit(LimitKind.WORKING_BYTES, ceiling),
            mainMemoryBytes = 0,
        ),
        checkpoint,
    )

    private companion object {
        /** Bien plus que [BEYOND_CEILING_BYTES] : la place ne borne pas. */
        const val ROOMY_BYTES = 16L * 1024 * 1024

        /** Seize pages : PdfBox allonge son fichier de seize pages à la fois, et le plafond se lit à cette échelle. */
        const val CEILING_BYTES = 64L * 1024
        const val WITHIN_CEILING_BYTES = 16 * 1024
        const val BEYOND_CEILING_BYTES = 1024 * 1024
    }
}
