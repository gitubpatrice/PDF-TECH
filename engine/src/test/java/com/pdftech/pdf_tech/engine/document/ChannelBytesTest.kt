package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile
import kotlin.random.Random

/** Les lectures du contrôle de structure dans le descripteur : positionnelles, entières, annulables. */
class ChannelBytesTest {
    @TempDir
    lateinit var tmp: File

    private val bytes = Random(11).nextBytes(10_000)

    private fun file() = RandomAccessFile(File(tmp, "f.bin").apply { writeBytes(bytes) }, "rw")

    @Test
    fun `reads the asked bytes, and leaves the descriptor's own position where it was`() {
        file().use { file ->
            file.seek(42)
            val source = ChannelBytes(file.channel) {}

            assertThat(source.length).isEqualTo(bytes.size.toLong())
            assertThat(source.read(9_000, 1_000)).isEqualTo(bytes.copyOfRange(9_000, 10_000))
            assertThat(file.filePointer).isEqualTo(42)
        }
    }

    @Test
    fun `a file shortened since the opening is an EOFException, never a short array`() {
        file().use { file ->
            val source = ChannelBytes(file.channel) {}
            file.setLength(9_500)

            assertThrows<EOFException> { source.read(9_000, 1_000) }
        }
    }

    @Test
    fun `the checkpoint runs before each read`() {
        var checkpoints = 0
        file().use { file ->
            val source = ChannelBytes(file.channel) { checkpoints++ }
            source.read(0, 10)
            source.read(100, 10)
        }

        assertThat(checkpoints).isEqualTo(2)
    }
}
