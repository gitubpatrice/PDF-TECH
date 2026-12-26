package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.PageText
import com.pdftech.pdf_tech.engine.contract.RenderOnlyReason
import com.pdftech.pdf_tech.engine.contract.SessionState
import com.pdftech.pdf_tech.engine.document.ContentPdf
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.PdfMemory
import com.pdftech.pdf_tech.engine.measure.MeasureCorpus
import com.pdftech.pdf_tech.engine.measure.Measures
import com.pdftech.pdf_tech.engine.measure.PartDDocuments
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.io.File

/**
 * Les plafonds d'une session, ceux que `Limits.VIEW` prend sur le tas de l'appareil (D-062, C.3.6), dans le vrai `:pdf` : un
 * document au plafond s'analyse, un cran au-dessus il est rendu seulement. Le plafond d'entrée, 200 Mio, est celui de Pivoter.
 */
internal class SessionCeilingsTest : SessionHarness(EngineService::class.java) {
    private val limits = Tools.ofThisProcess().sessionLimits
    private val folder by lazy { directoryOf(newWorkspace()) }

    @Test
    fun aSessionIsAnalysedUpToTheCeilingOfItsObjects() =
        assertCeiling(limits.analysis.objects.ceiling) { count -> drawnPage(objects = count.toInt()) }

    @Test
    fun aSessionIsAnalysedUpToTheCeilingOfItsPages() = assertCeiling(limits.analysis.pages.ceiling) { count ->
        val kids = (0 until count).joinToString(" ") { "${FIRST_PAGE + it} 0 R" }
        val pdf = HandWrittenPdf().put(1, "<< /Type /Catalog /Pages 2 0 R >>")
            .put(2, "<< /Type /Pages /Count $count /Kids [$kids] /MediaBox [0 0 612 792] >>")
        repeat(count.toInt()) { pdf.put(FIRST_PAGE + it, "<< /Type /Page /Parent 2 0 R >>") }
        written(pdf)
    }

    /** Un vrai chiffré, porté à la taille voulue par un commentaire devant son dernier `startxref`. */
    @Test
    fun aSessionIsAnalysedUpToTheCeilingOfAnEncryptedFile() =
        assertCeiling(limits.analysis.encryptedInputBytes.ceiling) { bytes ->
            val file = String(Corpus.file(OWNER_ONLY).readBytes(), Charsets.ISO_8859_1)
            val end = file.lastIndexOf("startxref")
            val comment = "%" + "x".repeat(bytes.toInt() - file.length - 2) + "\n"
            File(folder, "document.pdf").apply {
                writeBytes((file.substring(0, end) + comment + file.substring(end)).toByteArray(Charsets.ISO_8859_1))
                check(length() == bytes)
            }
        }

    /** Un document dont PdfBox décode 4 Mio : la mémoire d'une session, 2 Mio, déborde ; celle d'un outil, 8, les tiendrait. */
    @Test
    fun aSessionKeepsLittleOfItsDocumentInMemory() {
        val blanks = ByteArray(2 * PdfMemory.SESSION_MAIN_MEMORY_BYTES.toInt()) { ' '.code.toByte() }
        val pdf = ContentPdf.document("").put(1, "<< /Type /Catalog /Pages 2 0 R /Heavy $FIRST_FILLER 0 R >>")
            .putStream(FIRST_FILLER + 1, FIRST_FILLER) { out ->
                out.write("<< /N 1 >>".toByteArray())
                out.write(blanks)
            }
        val workspace = newWorkspace()

        assertThat(analysed(open(pdf.write(File(folder, "document.pdf")), workspace, analysis = true))).isEqualTo(SessionState.Analysed)

        assertThat(scratchOf(workspace)).isNotEmpty()
    }

    /**
     * La coexistence, sur demande (`-e mesures 1`) : pendant que Pivoter réécrit les documents au plafond de deux plafonds à la
     * fois, une session analysée au sien lit et relit une page au sien, dans le même `:pdf`, qui reste le même.
     */
    @Test
    fun aToolAndASessionAtTheirCeilingsShareTheHeap() {
        Measures.assumeAsked()
        Measures.requireNotDebuggable()
        MeasureCorpus.requireProductionCeilings()
        MeasureCorpus.assumeOnTheDevice()
        val session = open(drawnPage(limits.analysis.objects.ceiling.toInt()), analysis = true)
        assertThat(analysed(session)).isEqualTo(SessionState.Analysed)
        val engine = pidOf(PDF)

        for (case in MeasureCorpus.cases.filter { it.writes && MeasureCorpus.combines(it.input) }) {
            val input = Corpus.file(case.input)
            val workspace = newWorkspace()
            val tool = scope.async { played(case.request(workspace), opener(input), timeoutMillis = timeoutFor(input)).outcome }
            var readings = 0
            while (tool.isActive) {
                val text = runBlocking { withTimeout(timeoutFor(input)) { session.text(0) } }
                assertWithMessage(case.id).that((text as PageText.Read).isComplete).isTrue()
                readings++
            }

            assertWithMessage(case.id).that(awaited(tool)).isInstanceOf(Outcome.Done::class.java)
            assertWithMessage("lectures pendant ${case.id}").that(readings).isAtLeast(2)
            directoryOf(workspace).deleteRecursively()
        }
        assertThat(pidOf(PDF)).isEqualTo(engine)
    }

    private fun assertCeiling(ceiling: Long, document: (Long) -> File) {
        assertThat(analysisOf(document(ceiling))).isEqualTo(SessionState.Analysed)
        assertThat(analysisOf(document(ceiling + 1))).isEqualTo(SessionState.RenderOnly(RenderOnlyReason.TOO_LARGE))
    }

    /** Une page au plafond de caractères d'une session, dans un document de [objects] objets, l'objet 0 compris. */
    private fun drawnPage(objects: Int): File {
        val pdf = PartDDocuments.densePage(limits.pageCharacters)
        for (number in FIRST_FILLER until objects) pdf.put(number, "<< /N $number >>")
        return written(pdf)
    }

    private fun written(pdf: HandWrittenPdf) = pdf.write(File(folder, "document.pdf"), HandWrittenPdf.Table.CLASSIC)

    private companion object {
        const val FIRST_PAGE = 10
        const val FIRST_FILLER = 100
    }
}
