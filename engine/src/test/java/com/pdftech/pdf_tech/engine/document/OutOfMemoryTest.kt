package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException

/** Ce que [meansOutOfMemory] reconnaît pour un tas épuisé, et ce qu'il laisse (D-061, E5). */
class OutOfMemoryTest {
    @Test
    fun `a lack of memory in either form anywhere in the chain means the heap is exhausted`() {
        assertThat(OutOfMemoryError("sonde").meansOutOfMemory()).isTrue()
        assertThat(disguisedOutOfMemory().meansOutOfMemory()).isTrue()
        assertThat(wrapped(OutOfMemoryError("sonde")).meansOutOfMemory()).isTrue()
        assertThat(wrapped(disguisedOutOfMemory()).meansOutOfMemory()).isTrue()
    }

    @Test
    fun `only a null pointer thrown by a native of CharsetUtils is a lack of memory in disguise`() {
        assertThat(NullPointerException().meansOutOfMemory()).isFalse()
        assertThat(NullPointerException().apply { stackTrace = emptyArray() }.meansOutOfMemory()).isFalse()
        assertThat(thrownBy(NullPointerException(), CHARSET_UTILS, line = 12).meansOutOfMemory()).isFalse()
        assertThat(thrownBy(NullPointerException(), "java.lang.String", line = NATIVE_LINE).meansOutOfMemory()).isFalse()
        assertThat(thrownBy(IllegalStateException(), CHARSET_UTILS, line = NATIVE_LINE).meansOutOfMemory()).isFalse()
        assertThat(wrapped(NullPointerException()).meansOutOfMemory()).isFalse()
    }

    /** Le filet de l'ouverture laisse sortir un tas épuisé déguisé, et garde tout autre fichier mal formé. */
    @Test
    fun `a lack of memory in disguise is not a malformed file`() {
        val thrown = disguisedOutOfMemory()
        assertThat(assertThrows<NullPointerException> { DocumentOpener.orIfMalformed(MALFORMED) { throw thrown } })
            .isSameInstanceAs(thrown)
        assertThat(DocumentOpener.orIfMalformed(MALFORMED) { throw NullPointerException() }).isEqualTo(MALFORMED)
    }

    /** [thrown] enveloppé deux fois, comme PdfBox enveloppe parfois une erreur : la cause d'une cause. */
    private fun wrapped(thrown: Throwable) = IOException("écriture", IOException(thrown))

    /** [thrown], levé par une méthode de [className] à la ligne [line] ([NATIVE_LINE] : une native). */
    private fun <T : Throwable> thrownBy(thrown: T, className: String, line: Int): T = thrown.apply {
        stackTrace = arrayOf(StackTraceElement(className, "toIsoLatin1Bytes", null, line))
    }

    private companion object {
        const val CHARSET_UTILS = "libcore.util.CharsetUtils"
        const val MALFORMED = "mal formé"
    }
}
