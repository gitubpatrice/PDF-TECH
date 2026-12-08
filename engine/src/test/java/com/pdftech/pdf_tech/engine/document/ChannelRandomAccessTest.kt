package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.ClosedChannelException
import kotlin.random.Random

/**
 * Les lectures de PdfBox dans le descripteur de `:pdf` : ce que tient le fichier, à chaque position, par toute
 * lecture. Repris de Read Files Tech (`ChannelRandomAccessTest.kt`, commit 3f474a8) ; ajouté : le point d'annulation.
 */
class ChannelRandomAccessTest {
    @TempDir
    lateinit var tmp: File

    /** Trois pages de lecture et un peu plus : chaque frontière est franchie. */
    private val bytes = Random(7).nextBytes(3 * PAGE + 123)

    private var checkpoints = 0

    private fun file() = RandomAccessFile(File(tmp, "f.bin").apply { writeBytes(bytes) }, "r")

    private fun open(checkpoint: () -> Unit = { checkpoints++ }) =
        ChannelRandomAccess(file().channel, ChannelReads(), checkpoint)

    @Test
    fun `byte by byte, then in pieces across the pages, the file's own bytes`() {
        open().use { input ->
            val first = ByteArray(5000) { input.read().toByte() }
            val rest = ByteArray(bytes.size - 5000)
            assertThat(input.read(rest)).isEqualTo(rest.size)

            assertThat(first + rest).isEqualTo(bytes)
            assertThat(input.read()).isEqualTo(-1)
            assertThat(input.read(ByteArray(4))).isEqualTo(-1)
            assertThat(input.isEOF).isTrue()
        }
    }

    @Test
    fun `seek, peek and rewind move as PdfBox expects`() {
        open().use { input ->
            input.seek(8190)
            assertThat(input.peek()).isEqualTo(bytes[8190].toInt() and 0xFF)
            assertThat(input.position).isEqualTo(8190)
            assertThat(input.readFully(10)).isEqualTo(bytes.copyOfRange(8190, 8200))
            input.rewind(4)
            assertThat(input.position).isEqualTo(8196)
            assertThat(input.read()).isEqualTo(bytes[8196].toInt() and 0xFF)
            assertThat(input.available()).isEqualTo(bytes.size - 8197)
            assertThat(input.length()).isEqualTo(bytes.size.toLong())
        }
    }

    @Test
    fun `reading past the end is an end, readFully past it an EOFException, a closed file an IOException`() {
        val input = open()
        input.seek(bytes.size - 3L)
        assertThrows<EOFException> { input.readFully(4) }
        input.seek(bytes.size + 100L)
        assertThat(input.read()).isEqualTo(-1)
        assertThrows<IOException> { input.seek(-1) }

        input.close()
        assertThat(input.isClosed).isTrue()
        assertThrows<IOException> { input.read() }
    }

    @Test
    fun `the checkpoint runs once per page loaded, not per read`() {
        open().use { input ->
            input.readFully(bytes.size)
            assertThat(checkpoints).isEqualTo(4)

            input.seek(10)
            input.read()
            input.read()
            assertThat(checkpoints).isEqualTo(5)
        }
    }

    @Test
    fun `what the checkpoint throws comes out of the read as it is, not as an IOException PdfBox would catch`() {
        open { throw Stopped() }.use { input ->
            assertThrows<Stopped> { input.read() }
        }
    }

    @Test
    fun `a descriptor that fails is an InputReadException, kept even when the reader catches it`() {
        val reads = ChannelReads()
        val file = file()
        val input = ChannelRandomAccess(file.channel, reads) {}
        file.close() // un support retiré : le descripteur ne se lit plus

        val thrown = assertThrows<InputReadException> { input.read() }

        assertThat(thrown).hasCauseThat().isInstanceOf(ClosedChannelException::class.java)
        assertThat(reads.failure).isSameInstanceAs(thrown)
    }

    private class Stopped : RuntimeException()

    private companion object {
        const val PAGE = 4096
    }
}
