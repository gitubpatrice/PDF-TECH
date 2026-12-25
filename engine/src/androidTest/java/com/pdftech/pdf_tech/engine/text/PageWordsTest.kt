package com.pdftech.pdf_tech.engine.text

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.PageTree
import com.pdftech.pdf_tech.engine.document.TestOpenings
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.pdmodel.DefaultResourceCache
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * La lecture des mots d'une page sur des pages écrites exprès (D-062, D.1) : son plafond, son annulation, ce qu'elle
 * refuse sans perdre les autres pages. Les fichiers sont écrits octet par octet ([HandWrittenPdf]).
 */
class PageWordsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val owned = File(context.noBackupFilesDir, "page-words")

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        owned.deleteRecursively()
        owned.mkdirs()
    }

    @After
    fun tearDown() {
        owned.deleteRecursively()
    }

    @Test
    fun aPageOfAsManyGlyphsAsTheCeilingIsRead() {
        val reading = reading(page(text("abcd efg")), maxGlyphs = GLYPHS)

        assertThat(reading.texts()).containsExactly("abcd", "efg").inOrder()
    }

    /** Le plafond borne ce que la lecture tient, et pas seulement ce qu'elle rend. */
    @Test
    fun aReadingStopsAtTheCeiling() {
        var calls = 0

        val reading = reading(page(text("a".repeat(5_000))), maxGlyphs = GLYPHS) { calls++ }

        assertThat(reading).isEqualTo(PageReading.TooLarge)
        assertThat(calls).isLessThan(5 * GLYPHS)
    }

    @Test
    fun aPageBeyondTheCeilingIsTooLarge() {
        assertThat(reading(page(text("abcd efgh")), maxGlyphs = GLYPHS)).isEqualTo(PageReading.TooLarge)
    }

    /** PdfBox avale toute `IOException` d'un formulaire : le plafond n'en est pas une, et reste levé. */
    @Test
    fun aFormBeyondTheCeilingMakesThePageTooLarge() {
        val pdf = page("/F0 Do ${text("ab")}").put(FORM, form(text("abcdefghi")))

        assertThat(reading(pdf, maxGlyphs = GLYPHS)).isEqualTo(PageReading.TooLarge)
    }

    /** Un seul opérateur porte tout le texte : c'est entre deux glyphes que la lecture s'arrête. */
    @Test
    fun aReadingIsCancelledInTheMiddleOfOneText() {
        val cancelled = CancelledAfter(calls = 100)

        assertThrows(JobCancelledException::class.java) { reading(page(text("a".repeat(5_000))), checkpoint = cancelled) }

        assertThat(cancelled.calls).isLessThan(110)
    }

    /** Chaque formulaire dessine deux fois le suivant, sans un glyphe : 2⁴⁰ dessins, que seule l'annulation arrête. */
    @Test(timeout = 30_000)
    fun aReadingIsCancelledAmongFormsWithoutText() {
        val pdf = page("/F0 Do")
        repeat(DEPTH) { level ->
            pdf.put(FORM + level, form("/F0 Do /F0 Do", resources = "/XObject << /F0 ${FORM + level + 1} 0 R >>"))
        }
        pdf.put(FORM + DEPTH, form("q Q"))
        val cancelled = CancelledAfter(calls = 1_000)

        assertThrows(JobCancelledException::class.java) { reading(pdf, checkpoint = cancelled) }

        assertThat(cancelled.calls).isLessThan(1_100)
    }

    @Test
    fun aPagePdfBoxCannotReadLeavesTheOthers() {
        val pdf = document(text("avant"), text("perdu"), text("suite")).put(
            CONTENT + 1,
            text("perdu").let { "<< /Length ${it.length} /Filter /Inconnu >>\nstream\n$it\nendstream" },
        )

        opened(pdf).use { opened ->
            val readings = pagesOf(opened).map { PageWords(opened, GLYPHS).of(it) {} }

            assertThat(readings[0].texts()).containsExactly("avant")
            assertThat(readings[1]).isEqualTo(PageReading.Unreadable)
            assertThat(readings[2].texts()).containsExactly("suite")
        }
    }

    @Test
    fun aPageWithoutContentHasNoWords() {
        val pdf = document("").put(PAGE, "<< /Type /Page /Parent 2 0 R >>")

        assertThat(reading(pdf).texts()).isEmpty()
    }

    /** Sans le cache du document, chaque `Tf` relirait la police entière. */
    @Test
    fun aFontNamedAHundredTimesIsReadOnce() {
        val cache = CountingCache()
        opened(page((1..100).joinToString(" ") { text("a$it", y = 7 * it) })).use { opened ->
            opened.document.resourceCache = cache

            assertThat(PageWords(opened, maxGlyphs = 1_000).of(pagesOf(opened).single()) {}.texts()).hasSize(100)
        }

        assertThat(cache.fontsRead).isEqualTo(1)
    }

    /** Les rectangles des fils d'article ne changent pas l'ordre : celui du contenu, comme PDFium. */
    @Test
    fun wordsStayInTheOrderOfTheContentWhateverTheArticles() {
        val pdf = page(text("dedans", y = 700) + " " + text("dehors", y = 100), more = "/B [$BEAD 0 R]")
            .put(BEAD, "<< /Type /Bead /R [0 600 612 792] >>")

        assertThat(reading(pdf).texts()).containsExactly("dedans", "dehors").inOrder()
    }

    /** Les mots de la seule page de [pdf]. */
    private fun reading(pdf: HandWrittenPdf, maxGlyphs: Int = Int.MAX_VALUE, checkpoint: () -> Unit = {}): PageReading =
        opened(pdf).use { opened -> PageWords(opened, maxGlyphs).of(pagesOf(opened).single(), checkpoint) }

    private fun opened(pdf: HandWrittenPdf): OpenedDocument = TestOpenings.opened(pdf.write(File(owned, "page.pdf")), owned)

    private fun pagesOf(opened: OpenedDocument) = PageTree.of(opened.document.documentCatalog.cosObject) {}.slots

    private fun PageReading.texts(): List<String> = (this as PageReading.Words).words.map(PageWord::text)

    /** Un document d'une page de contenu [content], qui peut dessiner le formulaire [FORM] sous le nom `/F0`. */
    private fun page(content: String, more: String = "") = document(content, more = more)

    /** Un document dont chaque page porte l'un de [contents], sans `/Type` ; [more] s'ajoute à leur dictionnaire. */
    private fun document(vararg contents: String, more: String = ""): HandWrittenPdf {
        val kids = contents.indices.joinToString(" ") { "${PAGE + it} 0 R" }
        val pdf = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
            .put(2, "<< /Type /Pages /Kids [$kids] /Count ${contents.size} /MediaBox [0 0 612 792] /Resources 3 0 R >>")
            .put(3, "<< /Font << /H 4 0 R >> /XObject << /F0 $FORM 0 R >> >>")
            .put(4, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
        contents.forEachIndexed { index, content ->
            pdf.put(PAGE + index, "<< /Parent 2 0 R /Contents ${CONTENT + index} 0 R $more >>")
            pdf.put(CONTENT + index, "<< /Length ${content.length} >>\nstream\n$content\nendstream")
        }
        return pdf
    }

    private fun form(content: String, resources: String = "/Font << /H 4 0 R >>") =
        "<< /Type /XObject /Subtype /Form /BBox [0 0 612 792] /Resources << $resources >> /Length ${content.length} >>\n" +
            "stream\n$content\nendstream"

    private fun text(text: String, y: Int = 700) = "BT /H 12 Tf 50 $y Td ($text) Tj ET"

    /** Annulée au [limit]ᵉ appel, et à chacun des suivants, comme le drapeau d'une tâche. */
    private class CancelledAfter(calls: Int) : () -> Unit {
        private val limit = calls
        var calls = 0
            private set

        override fun invoke() {
            if (++calls >= limit) throw JobCancelledException()
        }
    }

    private class CountingCache : DefaultResourceCache() {
        var fontsRead = 0
            private set

        override fun put(indirect: COSObject, font: PDFont) {
            fontsRead++
            super.put(indirect, font)
        }
    }

    private companion object {
        /** Les glyphes de « abcd efg », espace comprise. */
        const val GLYPHS = 8
        const val DEPTH = 40

        const val PAGE = 10
        const val CONTENT = 20
        const val BEAD = 30
        const val FORM = 40
    }
}
