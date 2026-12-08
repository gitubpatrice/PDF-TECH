package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.Closeable
import java.io.IOException

/** Les lectures d'un descripteur, la première erreur retenue (§7) ; et la fermeture des ressources d'une ouverture. */
class ChannelReadsTest {
    private val reads = ChannelReads()

    @Test
    fun `a read that succeeds gives its value, and nothing is kept`() {
        assertThat(reads.of { 42 }).isEqualTo(42)
        assertThat(reads.failure).isNull()
    }

    @Test
    fun `the first failure is kept, whatever the reader does with it`() {
        val first = IOException("EIO")
        val thrown = assertThrows<InputReadException> { reads.of { throw first } }
        assertThrows<InputReadException> { reads.of { throw IOException("encore") } }

        assertThat(thrown).hasCauseThat().isSameInstanceAs(first)
        assertThat(reads.failure).isSameInstanceAs(thrown)
    }

    @Test
    fun `what is not an IOException goes through, and is not kept`() {
        assertThrows<IllegalStateException> { reads.of { error("pas une lecture") } }

        assertThat(reads.failure).isNull()
    }

    @Test
    fun `closeTogether closes each resource, never throws, and skips the missing ones`() {
        val closed = mutableListOf<String>()
        fun resource(name: String, fails: Boolean) = Closeable {
            closed += name
            if (fails) throw IOException(name)
        }

        closeTogether(resource("document", fails = true), null, resource("canal", fails = true), resource("mémoire", fails = false))

        assertThat(closed).containsExactly("document", "canal", "mémoire").inOrder()
    }
}
