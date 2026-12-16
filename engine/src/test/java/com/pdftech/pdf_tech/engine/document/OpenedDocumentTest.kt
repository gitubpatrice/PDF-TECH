package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

/** Ce que relève [OpenedDocument.checked] après une étape sur le document (D-059 ; D-060, décision 4, F1 à F4). */
class OpenedDocumentTest {
    @TempDir
    lateinit var folder: File

    /**
     * Un tas épuisé l'emporte sur le manque de place qu'une étape a avalé avant lui : le client doit l'apprendre pour
     * arrêter `:pdf` (§3), et il dit alors ce qui manque au document. Sans lui, l'étape relève ce manque.
     */
    @Test
    fun `an exhausted heap prevails over a lack of room swallowed before it`() =
        assertPrevailsOverASwallowedLackOfRoom(OutOfMemoryError("sonde"))

    /** De même sous la forme qu'Android lui donne dans `String.getBytes` ([meansOutOfMemory] ; D-061, E5). */
    @Test
    fun `a heap exhausted in the form Android gives it prevails as well`() =
        assertPrevailsOverASwallowedLackOfRoom(disguisedOutOfMemory())

    private fun assertPrevailsOverASwallowedLackOfRoom(exhausted: Throwable) {
        val memory = PdfMemory(TestOpenings.scratchIn(folder), ROOM_BYTES, TestLimits.NO_WORKING_CEILING, mainMemoryBytes = 0)
        val input = File(folder, "entree.pdf").also { file ->
            PDDocument().use { document ->
                document.addPage(PDPage())
                document.save(file)
            }
        }

        (TestOpenings.opening(input, memory) as Opening.Opened).document.use { document ->
            val thrown = assertThrows<Throwable> {
                document.checked {
                    swallowALackOfRoom(document)
                    throw exhausted
                }
            }
            assertThat(thrown).isSameInstanceAs(exhausted)
            assertThrows<DiskFullException> { document.checked { swallowALackOfRoom(document) } }
        }
    }

    /** Un flux bien plus grand que [ROOM_BYTES], dont l'échec est avalé, comme PdfBox le ferait pour réparer. */
    private fun swallowALackOfRoom(document: OpenedDocument) {
        try {
            document.document.document.createCOSStream().createRawOutputStream().use { it.write(ByteArray(BEYOND_ROOM_BYTES)) }
        } catch (expected: IOException) {
            // Avalé : c'est ce que l'étape doit relever.
        }
    }

    private companion object {
        const val ROOM_BYTES = 64L * 1024
        const val BEYOND_ROOM_BYTES = 1024 * 1024
    }
}
