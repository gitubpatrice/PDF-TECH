package com.pdftech.pdf_tech.engine.text

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.tom_roush.pdfbox.contentstream.PDContentStream
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.util.Matrix
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.InputStream
import java.util.Random

/**
 * Le contenu sans ses tracés (D-062, D.4.2), lu jeton par jeton par le lecteur de PdfBox, comme `PDFStreamEngine` : seuls des
 * tracés et des couleurs y manquent.
 */
class UnpaintedContentTest {
    @Test
    fun pathsAndColoursAreLeftOutWithTheirNumbers() {
        val content = "0.5 0 0 rg 10.25 -20 m +30 .5 l\n1 2 3 4 5 6 c h f* 0 0 9 9 re W* n BT /H 12.5 Tf (a) Tj ET 1 w 3 4 l"

        // Le dernier, que rien ne suit, reste : c'est à PdfBox de dire où finit un contenu.
        assertThat(unpainted(content)).isEqualTo(plain("BT /H 12.5 Tf (a) Tj ET 3 4 l"))
    }

    @Test
    fun whatOnlyLooksLikeAPathStays() {
        listOf(
            "ET (1 2 m ) Tj ",
            "ET(1 2 m ) Tj ",
            "ET<12 c > Tj ",
            "ET[1 2 (3 4 l )] TJ ",
            "/m 12 Tf ",
            "1 2 mm ",
            "1 2 scnx ",
            "1 2 Td ",
            "[1 2] 0 d ",
            "/P 1 scn ",
            "BT % 1 2 m ( \n (b) Tj ",
            "(a)'1 2 Td ",
            "1 ${"0".repeat(600)} l ET ",
        ).forEach { content -> assertWithMessage(content).that(unpainted(content)).isEqualTo(plain(content)) }
    }

    /** PdfBox lit des octets d'avance pour trouver la fin d'une image : ils peuvent couper un tracé ou une chaîne n'importe où. */
    @Test
    fun anInlineImageLeavesWhatFollowsItWhole() {
        repeat(24) { width ->
            val padding = "9".repeat(width + 1)
            val blanks = " ".repeat(width)
            listOf(
                "($padding 1 2 m 3 4 l ) Tj ",
                "Q $padding 0 0 1 k (a) Tj ",
                "${blanks}Q 7 0 0 1 k (a) Tj ",
                "${blanks}EMC 7 0 0 1 k (a) Tj ",
                "${blanks}S 1 2 Td (a) Tj ",
                "${blanks}7 0 0 1 k (1 2 m ) Tj ",
                "$blanks(1 2 m ) Tj ",
                "$blanks/m 12 Tf ",
            ).forEach { follows ->
                val content = "BI /W 4 /H 1 /BPC 8 /CS /G ID 1 l EI ${follows}1 2 m (b) Tj "

                assertWithMessage(content).that(withoutPaths(unpainted(content))).isEqualTo(withoutPaths(plain(content)))
            }
        }
    }

    @Test
    fun anyMixtureKeepsEverythingButItsPaths() {
        val paths = listOf("1.5 2 m", "3 -4.25 l", "0 0 1 1 re", "f", "W* n", "1 0 0 RG", "0.5 g")
        val image = "BI /W 1 /H 1 /BPC 8 /CS /G ID x EI"
        val others = listOf("BT", "(1 2 m ) Tj", "<31 c > Tj", "/F1 9 Tf", "1 0 0 1 5.5 6 cm", "[(a) -20.5 (l )] TJ", "q", "Q", image)
        val blanks = listOf(" ", "\n", "\r\n", "\t ", "  ")
        val random = Random(1)
        repeat(500) {
            val content = (1..30).joinToString("") {
                (if (random.nextBoolean()) paths else others).drawnBy(random) + blanks.drawnBy(random)
            }

            assertWithMessage(content).that(withoutPaths(unpainted(content))).isEqualTo(withoutPaths(plain(content)))
        }
    }

    @Test
    fun theCheckpointIsReadAtEachPathLeftOut() {
        var left = 3

        assertThrows(JobCancelledException::class.java) {
            read("1 2 l ".repeat(5)) { content, operators ->
                UnpaintedContent(content, operators) { if (left-- == 0) throw JobCancelledException() }
            }
        }
    }

    private fun List<String>.drawnBy(random: Random) = this[random.nextInt(size)]

    private fun unpainted(content: String) = read(content) { stream, operators -> UnpaintedContent(stream, operators) {} }

    private fun plain(content: String) = read(content) { stream, _ -> stream }

    private fun withoutPaths(operators: List<String>) = operators.filterNot { it.substringAfterLast(' ') in PATHS }

    /** Les opérateurs de [content] lus à travers [through], leurs opérandes devant ; d'une image en ligne, ses octets aussi. */
    private fun read(content: String, through: (InputStream, ExecutedOperators) -> InputStream): List<String> {
        val executed = ExecutedOperators()
        val parser = PDFStreamParser(Content(through(content.byteInputStream(Charsets.ISO_8859_1), executed)))
        val operators = mutableListOf<String>()
        val operands = mutableListOf<Any>()
        while (true) {
            val token = parser.parseNextToken() ?: return operators
            if (token is Operator) {
                token.imageData?.let { operands.addAll(it.toList()) }
                operators += (operands + token.name).joinToString(" ")
                operands.clear()
                executed.add()
            } else {
                operands += token
            }
        }
    }

    private class Content(private val stream: InputStream) : PDContentStream {
        override fun getContents(): InputStream = stream

        override fun getResources(): PDResources? = null

        override fun getBBox(): PDRectangle? = null

        override fun getMatrix(): Matrix? = null
    }

    private companion object {
        val PATHS = setOf("m", "l", "re", "f", "S", "W*", "n", "RG", "g", "k")
    }
}
