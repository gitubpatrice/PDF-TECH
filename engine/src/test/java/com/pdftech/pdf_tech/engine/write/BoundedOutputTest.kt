package com.pdftech.pdf_tech.engine.write

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.OutputStream

/** La sortie bornée derrière son tampon (D-062, D.4.3) ; sa borne et son annulation se prouvent dans [WorkspaceTest]. */
class BoundedOutputTest {
    /** PdfBox écrit octet par octet : le fichier, lui, ne reçoit que des blocs. */
    @Test
    fun `small writes reach the file as one`() {
        val file = CountingFile()

        BoundedOutput.buffered(file, limitBytes = BYTES.toLong(), checkpoint = {}).use { output ->
            repeat(BYTES) { output.write(it) }
        }

        assertThat(file.written.toByteArray()).isEqualTo(ByteArray(BYTES, Int::toByte))
        assertThat(file.calls).isEqualTo(1)
    }

    private class CountingFile : OutputStream() {
        val written = ByteArrayOutputStream()
        var calls = 0

        override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            calls++
            written.write(bytes, offset, length)
        }
    }

    private companion object {
        const val BYTES = 1_000
    }
}
