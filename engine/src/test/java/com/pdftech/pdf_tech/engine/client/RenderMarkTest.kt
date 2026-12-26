package com.pdftech.pdf_tech.engine.client

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * La marque des passages dans PdfRenderer (D-062, A3 ; B.3), sur la JVM : ce qu'elle dit pendant un passage, après, et
 * à une mort que le client a demandée ou non, dont l'échéance d'un rendu ; la place qu'elle garde dès l'ouverture
 * (C.1, point 5). Les tests de `SessionLossTest` l'éprouvent d'un processus à l'autre, et sur un disque plein.
 */
class RenderMarkTest {
    @TempDir
    lateinit var workspace: File

    private val mark by lazy { RenderMark(workspace) }

    @Test
    fun `a pass is marked with its page until it returns`() {
        val during = mark.around(PAGE) { mark.blamedFor(cause = null) }

        assertThat(during).isEqualTo(PAGE)
        assertThat(mark.blamedFor(cause = null)).isNull()
    }

    @Test
    fun `the pass of an overlay blames the overlay, not its page`() {
        val overlay = Passage(LONGEST_PAGE, isOverlay = true)

        val during = mark.around(overlay) { markFile().length() to mark.blamedFor(StopCause.RenderDeadline) }

        assertThat(during).isEqualTo(RenderMark.SIZE.toLong() to overlay)
        assertThat(mark.blamedFor(cause = null)).isNull()
    }

    @Test
    fun `a pass that throws is unmarked too`() {
        assertThrows<IllegalStateException> { mark.around(PAGE) { error("page refusée") } }

        assertThat(mark.blamedFor(cause = null)).isNull()
    }

    @Test
    fun `a stop the client asked for blames no page`() {
        val during = mark.around(PAGE) { ASKED.map(mark::blamedFor) }

        assertThat(during).containsExactly(null, null, null)
    }

    @Test
    fun `a render past its deadline blames the page of the mark`() {
        val during = mark.around(PAGE) { mark.blamedFor(StopCause.RenderDeadline) }

        assertThat(during).isEqualTo(PAGE)
        assertThat(mark.blamedFor(StopCause.RenderDeadline)).isNull()
    }

    @Test
    fun `a mark written in part blames no page`() {
        val during = mark.around(LONG_PAGE) {
            val file = markFile()
            val written = file.readText()
            // Ce qu'une écriture lue en partie montrerait : le début du numéro sur le blanc, sans sa fin.
            file.writeText(written.take(2).padEnd(written.length, RenderMark.BLANK))
            mark.blamedFor(cause = null)
        }

        assertThat(during).isNull()
    }

    @Test
    fun `the mark keeps its room from the opening on`() {
        mark.around(RenderMark.OPENING) {}
        val file = markFile()
        assertThat(file.length()).isEqualTo(RenderMark.SIZE.toLong())

        val during = mark.around(LONG_PAGE) { markFile().length() to mark.blamedFor(cause = null) }

        assertThat(during).isEqualTo(RenderMark.SIZE.toLong() to LONG_PAGE)
        assertThat(markFile()).isEqualTo(file)
        assertThat(file.length()).isEqualTo(RenderMark.SIZE.toLong())
        assertThat(mark.blamedFor(cause = null)).isNull()
    }

    @Test
    fun `a pass whose mark cannot be written still happens`() {
        val gone = RenderMark(File(workspace, "absent"))

        assertThat(gone.around(PAGE) { "fait" }).isEqualTo("fait")
        assertThat(gone.blamedFor(cause = null)).isNull()
    }

    /** Le seul fichier de l'espace de travail : celui de la marque, là depuis le premier passage. */
    private fun markFile(): File = workspace.listFiles().orEmpty().single()

    private companion object {
        val PAGE = Passage(7)
        val LONG_PAGE = Passage(1234)
        const val LONGEST_PAGE = Int.MAX_VALUE

        /** Les arrêts demandés pour une raison qui n'est pas le passage en cours. */
        val ASKED = listOf(StopCause.Watchdog, StopCause.Exhausted, StopCause.RendererSpoiled)
    }
}
