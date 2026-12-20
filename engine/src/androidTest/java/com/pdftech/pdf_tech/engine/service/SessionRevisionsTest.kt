package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf.Table
import com.pdftech.pdf_tech.engine.pages.HiddenRevisions
import com.pdftech.pdf_tech.engine.pages.MarkedPage
import org.junit.Test
import java.io.File

/**
 * Les révisions cachées, vues d'une session (D-062, B.5, points 3 et 7 ; B.5.2) : là où PdfRenderer en a le défaut
 * (Android 11 à 15, [HiddenRevisions.onThisDevice]), une session dit `hidesRevisions` d'un fichier dont il ne
 * verrait pas la révision d'une page, ou dont la détection ne conclut pas ; ailleurs, jamais. Jusqu'à la copie de
 * B.5.3, elle montre l'original, comme PdfRenderer le dessine. Les fichiers sont des pages marquées ([MarkedPage]),
 * tournées par une révision de Pivoter.
 */
internal class SessionRevisionsTest : SessionHarness() {
    private val folder = directoryOf(newWorkspace())

    /** Seule la page compressée d'un hybride, une fois révisée, a une révision que PdfRenderer ne voit pas. */
    @Test
    fun onlyTheRevisedCompressedPageOfAHybridHidesItsRevision() {
        for (table in listOf(Table.HYBRID, Table.STREAM)) {
            for (compressed in listOf(false, true)) {
                val name = "$table-${if (compressed) "compressee" else "en-clair"}"
                val input = MarkedPage.write(File(folder, "$name.pdf"), table, compressed)
                val revised = MarkedPage.revised(input, File(folder, "$name-revision.pdf"))
                val hidden = table == Table.HYBRID && compressed && HiddenRevisions.onThisDevice

                assertWithMessage(name).that(hidesRevisions(input)).isFalse()
                assertWithMessage("$name, révisée").that(hidesRevisions(revised)).isEqualTo(hidden)
            }
        }
    }

    /** Une chaîne de références qui ne se suit pas ne se juge pas : là où PdfRenderer a le défaut, elle peut cacher. */
    @Test
    fun aChainThatCannotBeFollowedMayHideARevisionWherePdfRendererHasTheFlaw() {
        val file = MarkedPage.write(File(folder, "classique.pdf"), Table.CLASSIC, compressed = false)
        val text = file.readBytes().toString(Charsets.ISO_8859_1)
        val start = text.lastIndexOf(STARTXREF) + STARTXREF.length
        // Le dernier `startxref` désigne le début du fichier : rien n'y est une section ; PDFium reconstruit la table.
        val broken = text.substring(0, start) + text.substring(start).replaceFirst(Regex("""\d+"""), "0")
        val unfollowed = File(folder, "chaine-cassee.pdf").apply { writeBytes(broken.toByteArray(Charsets.ISO_8859_1)) }

        assertThat(hidesRevisions(unfollowed)).isEqualTo(HiddenRevisions.onThisDevice)
    }

    /**
     * Ce que dit de [file] la session qui l'ouvre ; elle le rend comme PdfRenderer le dessine, puis se ferme, sa fin
     * vue.
     */
    private fun hidesRevisions(file: File): Boolean {
        val session = open(file)
        assertRendersAsPdfRenderer(session, file = file)
        session.close()
        ended(session)
        return session.hidesRevisions
    }

    private companion object {
        const val STARTXREF = "startxref"
    }
}
