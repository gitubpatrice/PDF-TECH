package com.pdftech.pdf_tech.engine.text

import android.os.Debug
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.PageWord
import com.pdftech.pdf_tech.engine.document.ContentPdf.CONTENT
import com.pdftech.pdf_tech.engine.document.ContentPdf.FORM
import com.pdftech.pdf_tech.engine.document.ContentPdf.PAGE
import com.pdftech.pdf_tech.engine.document.ContentPdf.document
import com.pdftech.pdf_tech.engine.document.ContentPdf.form
import com.pdftech.pdf_tech.engine.document.ContentPdf.stream
import com.pdftech.pdf_tech.engine.document.ContentPdf.text
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.Limit
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.Opening
import com.pdftech.pdf_tech.engine.document.PageTree
import com.pdftech.pdf_tech.engine.document.PdfBoxCaches
import com.pdftech.pdf_tech.engine.document.PdfBoxSetup
import com.pdftech.pdf_tech.engine.document.PdfMemory
import com.pdftech.pdf_tech.engine.document.StaticTables
import com.pdftech.pdf_tech.engine.document.TestLimits
import com.pdftech.pdf_tech.engine.document.TestOpenings
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.pdmodel.DefaultResourceCache
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * La lecture des mots d'une page sur des pages écrites exprès (D-062, D.1) : ce qu'elle borne, son annulation, ce qu'elle
 * garde d'une page abîmée et dit incomplet. Les fichiers sont écrits octet par octet ([HandWrittenPdf]).
 */
class PageWordsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val owned = File(context.noBackupFilesDir, "page-words")

    @Before
    fun setUp() {
        PdfBoxSetup.init(context)
        owned.deleteRecursively()
        owned.mkdirs()
    }

    @After
    fun tearDown() {
        owned.deleteRecursively()
    }

    @Test
    fun aPageOfAsManyCharactersAsTheCeilingIsRead() {
        val reading = reading(page(text("abcd efg")), maxCharacters = CEILING)

        assertThat(reading.texts()).containsExactly("abcd", "efg").inOrder()
        assertThat(reading.isComplete).isTrue()
    }

    /** Le plafond borne ce que la lecture tient, et pas seulement ce qu'elle rend. */
    @Test
    fun aReadingStopsAtTheCeiling() {
        var calls = 0

        val reading = reading(page(text("a".repeat(5_000))), maxCharacters = CEILING) { calls++ }

        assertThat(reading.isComplete).isFalse()
        assertThat(calls).isLessThan(5 * CEILING)
    }

    @Test
    fun aPageBeyondTheCeilingKeepsWhatWasReadAndSaysSo() {
        val reading = reading(page(text("abcd efgh")), maxCharacters = CEILING)

        assertThat(reading.texts()).containsExactly("abcd", "efg").inOrder()
        assertThat(reading.isComplete).isFalse()
    }

    /** PdfBox avale toute `IOException` d'un formulaire, et continue la page : le plafond n'en est pas une, et l'arrête. */
    @Test
    fun aFormBeyondTheCeilingStopsThePage() {
        var calls = 0
        val pdf = page("/F0 Do " + "q Q ".repeat(1_000)).put(FORM, form(text("abcdefghi")))

        val reading = reading(pdf, maxCharacters = CEILING) { calls++ }

        assertThat(reading.texts()).containsExactly("abcdefgh")
        assertThat(reading.isComplete).isFalse()
        assertThat(calls).isLessThan(5 * CEILING)
    }

    /** Une `/ToUnicode` donne cent caractères à chaque « a » : le tas les tient tous, le plafond les compte tous. */
    @Test
    fun aGlyphCountsForAllItsCharacters() {
        val long = "0041".repeat(100)
        val map = "1 begincodespacerange <00> <FF> endcodespacerange 1 beginbfchar <61> <$long> endbfchar"
        val pdf = page(text("aaa"))
            .put(4, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding /ToUnicode 5 0 R >>")
            .put(5, stream(map))

        val reading = reading(pdf, maxCharacters = 250)

        assertThat(reading.texts()).containsExactly("A".repeat(200))
        assertThat(reading.isComplete).isFalse()
    }

    /** Le texte d'une page dessinée est celui de la page nue, dans un formulaire aussi, après une image en ligne aussi. */
    @Test
    fun aDrawingAroundTheTextTakesNothingFromIt() {
        val drawing = "0.5 g 1.5 2 m 3 4 l S"
        val image = "BI /W 1 /H 1 /BPC 8 /CS /G ID x EI"
        val pdf = page("$image Q $drawing ${text("un")} $drawing /F0 Do $drawing ${text("trois", y = 500)} $drawing")
            .put(FORM, form("$drawing ${text("deux", y = 600)} $drawing"))

        val reading = reading(pdf, maxCharacters = 100)

        assertThat(reading.texts()).containsExactly("un", "deux", "trois").inOrder()
        assertThat(reading.isComplete).isTrue()
    }

    /** PdfBox ferait de chaque nombre d'un tracé un objet, et bien plus : un graphique en prenait 25 s (D-062, D.4.2). */
    @Test
    fun aPathIsNotReadByPdfBox() {
        // La police, et ce que PdfBox charge à sa première lecture : hors du compte.
        assertThat(reading(page(text("fin"))).texts()).containsExactly("fin")
        val pdf = page("1.25 2.5 l ".repeat(PATHS) + text("fin")).write(File(owned, "traces.pdf"))

        TestOpenings.opened(pdf, owned).use { opened ->
            val page = PageTree.of(opened.document.documentCatalog.cosObject) {}.slots.single()
            val allocated = allocatedByThisThread {
                assertThat(PageWords(opened, maxCharacters = 100).of(page) {}.texts()).containsExactly("fin")
            }
            // Un compte nul dirait un compteur éteint, pas une lecture sobre.
            assertThat(allocated).isGreaterThan(0)
            assertThat(allocated / PATHS).isLessThan(BYTES_OF_A_PATH)
        }
    }

    /** Les octets que ce seul fil alloue pendant [work]. */
    // DEPRECATION : la seule mesure par fil d'Android ; celles qui la remplacent comptent tout le processus.
    @Suppress("DEPRECATION")
    private fun allocatedByThisThread(work: () -> Unit): Int {
        Debug.startAllocCounting()
        try {
            Debug.resetThreadAllocSize()
            work()
            return Debug.getThreadAllocSize()
        } finally {
            Debug.stopAllocCounting()
        }
    }

    /** PdfBox empile les opérandes jusqu'à l'opérateur qui les prend, et lit un tableau d'un seul tenant. */
    @Test
    fun operandsAreBoundedBetweenTwoOperators() {
        val many = ContentBudget.MAX_OPERAND_BYTES / 2 + 1

        listOf("1 ".repeat(many), "[" + "1 ".repeat(many) + "] TJ").forEach { operands ->
            val reading = reading(page(text("avant") + " " + operands + " " + text("suite")))

            assertThat(reading.texts()).containsExactly("avant")
            assertThat(reading.isComplete).isFalse()
        }
    }

    /** Chaque opérateur rend ses opérandes : une page peut en porter bien plus en tout. */
    @Test
    fun operandsTakenByTheirOperatorNoLongerCount() {
        val operands = "[" + "1 ".repeat(ContentBudget.MAX_OPERAND_BYTES / 4) + "] TJ "

        val reading = reading(page("BT /H 12 Tf ET " + operands.repeat(4) + text("suite")))

        assertThat(reading.texts()).containsExactly("suite")
        assertThat(reading.isComplete).isTrue()
    }

    /** Un `Do` tient ses opérandes pendant tout le formulaire qu'il dessine : emboîtés, ils s'ajoutent. */
    @Test
    fun operandsHeldByNestedFormsAddUp() {
        val heavy = "/F0 " + "1 ".repeat(ContentBudget.MAX_OPERAND_BYTES / 5) + "Do"
        fun nested(vararg contents: String) = contents.drop(1).foldIndexed(page(contents.first())) { level, pdf, content ->
            pdf.put(FORM + level, form(content, resources = "/Font << /H 4 0 R >> /XObject << /F0 ${FORM + level + 1} 0 R >>"))
        }

        val held = reading(nested(heavy, heavy, heavy, text("perdu")))
        val released = reading(nested("$heavy $heavy $heavy", text("lu")))

        assertThat(held.texts()).isEmpty()
        assertThat(held.isComplete).isFalse()
        assertThat(released.isComplete).isTrue()
    }

    /** PdfBox a un autre chemin pour un groupe de transparence, qui dessine le même texte. */
    @Test
    fun aTransparencyGroupIsBoundedLikeAForm() {
        fun drawing(content: String) = reading(page("/F0 Do").put(FORM, form(content, more = "/Group << /S /Transparency >>")))

        val light = drawing(text("lu"))
        val heavy = drawing(text("avant") + " " + "1 ".repeat(ContentBudget.MAX_OPERAND_BYTES) + text("suite"))

        assertThat(light.texts()).containsExactly("lu")
        assertThat(light.isComplete).isTrue()
        assertThat(heavy.texts()).containsExactly("avant")
        assertThat(heavy.isComplete).isFalse()
    }

    /** Un état graphique empilé reste tenu jusqu'à son `Q`, ou jusqu'à la fin du formulaire qui l'a empilé. */
    @Test
    fun savedStatesAreBounded() {
        val many = ContentBudget.MAX_SAVED_STATES + 1

        val piled = reading(page("q ".repeat(many) + text("perdu")))
        val balanced = reading(page("q Q ".repeat(many) + text("lu")))
        val leftByForms = reading(page("/F0 Do ".repeat(many) + text("lu")).put(FORM, form("q")))

        assertThat(piled.texts()).isEmpty()
        assertThat(piled.isComplete).isFalse()
        listOf(balanced, leftByForms).forEach { reading ->
            assertThat(reading.texts()).containsExactly("lu")
            assertThat(reading.isComplete).isTrue()
        }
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

    /** Un signe sans chiffre arrête PdfBox au milieu de la page, dont les filtres sont bons. */
    @Test
    fun aPagePdfBoxCannotReadLeavesTheOthers() {
        val pdf = document(text("avant"), text("lu") + " + " + text("perdu"), text("suite"))

        opened(pdf).use { opened ->
            val readings = pagesOf(opened).map { PageWords(opened, CEILING).of(it) {} }

            assertThat(readings.map { it.texts() }).containsExactly(listOf("avant"), listOf("lu"), listOf("suite")).inOrder()
            assertThat(readings.map { it.isComplete }).containsExactly(true, false, true).inOrder()
        }
    }

    /** PdfBox saute un formulaire qu'il ne lit pas, et n'en dit rien : la page garde le reste, et se dit incomplète. */
    @Test
    fun aFormPdfBoxCannotReadLeavesThePageIncomplete() {
        val pdf = page(text("avant") + " /F0 Do " + text("suite", y = 100))
            .put(FORM, form(text("perdu"), more = "/Filter /Inconnu"))

        val reading = reading(pdf)

        assertThat(reading.texts()).containsExactly("avant", "suite").inOrder()
        assertThat(reading.isComplete).isFalse()
    }

    /**
     * Un contenu que PdfBox décoderait en allouant d'après un nombre du fichier ne se lit pas, seul, parmi d'autres ou dans un
     * formulaire, et la page se dit incomplète. Sous ce filtre, PdfBox n'emploie pas ces lignes : sans le jugement, tout se lirait.
     */
    @Test
    fun aContentThatDecodesWithoutBoundIsNotRead() {
        val hostile = "/Filter /ASCIIHexDecode /DecodeParms << /Predictor 12 /Columns 268435456 >>"
        val lost = text("perdu").toByteArray().joinToString("", postfix = ">") { "%02X".format(it) }

        val alone = reading(page("").put(CONTENT, stream(lost, more = hostile)))
        assertThat(alone.texts()).isEmpty()
        assertThat(alone.isComplete).isFalse()

        val pair = page("").put(CONTENT, "[$FORM 0 R $BEAD 0 R]")
        val among = reading(pair.put(FORM, stream(text("avant"))).put(BEAD, stream(lost, more = hostile)))
        assertThat(among.texts()).isEmpty()
        assertThat(among.isComplete).isFalse()

        val form = reading(page(text("avant") + " /F0 Do " + text("suite", y = 100)).put(FORM, form(lost, more = hostile)))
        assertThat(form.texts()).containsExactly("avant", "suite").inOrder()
        assertThat(form.isComplete).isFalse()
    }

    /** Des fautes que bien des générateurs commettent, et qui ne perdent aucun texte. */
    @Test
    fun aStrayRestoreOrAnOperatorWithoutOperandsLosesNoWord() {
        val reading = reading(page("Q cm Do " + text("lu")))

        assertThat(reading.texts()).containsExactly("lu")
        assertThat(reading.isComplete).isTrue()
    }

    @Test
    fun aPageWithoutContentHasNoWords() {
        val pdf = document("").put(PAGE, "<< /Type /Page /Parent 2 0 R >>")

        val reading = reading(pdf)

        assertThat(reading.texts()).isEmpty()
        assertThat(reading.isComplete).isTrue()
    }

    /** Sans le cache du document, chaque `Tf` relirait la police entière. */
    @Test
    fun aFontNamedAHundredTimesIsReadOnce() {
        val cache = CountingCache()
        opened(page((1..100).joinToString(" ") { text("a$it", y = 7 * it) })).use { opened ->
            opened.document.resourceCache = cache

            assertThat(PageWords(opened, maxCharacters = 1_000).of(pagesOf(opened).single()) {}.texts()).hasSize(100)
        }

        assertThat(cache.fontsRead).isEqualTo(1)
    }

    /** PdfBox mettrait en tête « article », qu'un fil d'article entoure : l'ordre reste celui du contenu, comme PDFium. */
    @Test
    fun wordsStayInTheOrderOfTheContentWhateverTheArticles() {
        val pdf = page(text("avant", y = 100) + " " + text("article", y = 700), more = "/B [$BEAD 0 R]")
            .put(BEAD, "<< /Type /Bead /R [0 600 612 792] >>")

        assertThat(reading(pdf).texts()).containsExactly("avant", "article").inOrder()
    }

    /**
     * PdfBox laisse ouverts le contenu décodé d'un formulaire et l'entrée de son second filtre : cent dessins en
     * demanderaient sept fois le plafond.
     */
    @Test
    fun aFormDrawnManyTimesGivesBackItsWorkingMemory() {
        val pdf = page("/F0 Do ".repeat(100) + text("lu")).put(FORM, blanks(DECODED_BYTES))

        val reading = opened(pdf, bounded).use { opened -> PageWords(opened, CEILING).of(pagesOf(opened).single()) {} }

        assertThat(reading.texts()).containsExactly("lu")
        assertThat(reading.isComplete).isTrue()
    }

    /**
     * Un formulaire-bombe, dont PdfBox avale le dépassement : la page s'arrête là, sans décoder les suivants, et la page
     * d'après se lit. Que le plafond vienne du document ou de la place libre.
     */
    @Test
    fun aFormThatOutgrowsTheWorkingMemoryStopsItsPageAlone() {
        val pdf = document(text("avant") + " /F0 Do " + text("suite", y = 100), text("lu"))
            .put(FORM, blanks(2 * WORKING_BYTES.toInt()))

        listOf(bounded, narrow).forEach { memory ->
            opened(pdf, memory).use { opened ->
                val readings = pagesOf(opened).map { PageWords(opened, CEILING).of(it) {} }

                assertThat(readings.map { it.texts() }).containsExactly(listOf("avant"), listOf("lu")).inOrder()
                assertThat(readings.map { it.isComplete }).containsExactly(false, true).inOrder()
            }
        }
    }

    /** Un contenu qui se décode en Mio d'espaces, sans un opérateur ni un glyphe où lire l'annulation. */
    @Test
    fun aReadingIsCancelledWhileAStreamIsDecoded() {
        val cancelled = CancelledAfter(calls = 100)
        var reading = false
        val pdf = page("").put(CONTENT, blanks(2 * WORKING_BYTES.toInt()))

        opened(pdf) { if (reading) cancelled() }.use { opened ->
            val page = pagesOf(opened).single()
            reading = true
            assertThrows(JobCancelledException::class.java) { PageWords(opened, CEILING).of(page, cancelled) }
            reading = false
        }

        assertThat(cancelled.calls).isLessThan(110)
    }

    /** Un opérateur hors norme reste dans une table de PdfBox jusqu'à la fin de la page ; répété, il n'y est qu'une fois. */
    @Test
    fun operatorsOutsideTheNormAreBounded() {
        val many = ContentBudget.MAX_STRAY_BYTES / ContentBudget.STRAY_BYTES

        val beyond = reading(page(strays(many) + " " + text("perdu")))
        val within = reading(page(strays(many / 2) + " " + text("lu")))
        val repeated = reading(page("zz ".repeat(2 * many) + text("lu")))

        assertThat(beyond.texts()).isEmpty()
        assertThat(beyond.isComplete).isFalse()
        listOf(within, repeated).forEach { reading ->
            assertThat(reading.texts()).containsExactly("lu")
            assertThat(reading.isComplete).isTrue()
        }
    }

    /** Chaque nom d'un contenu reste dans une table de PdfBox : la page les y oublie à mesure. */
    @Test
    fun theNamesOfAPageAreForgottenAsItIsRead() {
        val names = 100_000
        PdfBoxCaches.clear()

        val reading = reading(page((1..names).joinToString(" ") { "/zz$it MP" } + " " + text("lu")))

        assertThat(reading.texts()).containsExactly("lu")
        assertThat(StaticTables.names.size).isLessThan(names / 2)
    }

    /** Ce qu'une page a laissé dans les tables statiques part au vidage suivant. */
    @Test
    fun whatAPageLeftInTheTablesIsForgotten() {
        PdfBoxCaches.clear()
        reading(page("zz " + text("lu")))
        assertThat(StaticTables.operators.keys).contains("zz")

        PdfBoxCaches.clear()

        assertThat(StaticTables.operators.keys).doesNotContain("zz")
    }

    /** Les mots de la seule page de [pdf]. */
    private fun reading(pdf: HandWrittenPdf, maxCharacters: Int = Int.MAX_VALUE, checkpoint: () -> Unit = {}): PageReading =
        opened(pdf).use { opened -> PageWords(opened, maxCharacters).of(pagesOf(opened).single(), checkpoint) }

    private fun opened(pdf: HandWrittenPdf, memory: PdfMemory = roomy, checkpoint: () -> Unit = {}): OpenedDocument {
        val opening = TestOpenings.opening(pdf.write(File(owned, "page.pdf")), memory, checkpoint = checkpoint)
        return (opening as Opening.Opened).document
    }

    private fun pagesOf(opened: OpenedDocument) = PageTree.of(opened.document.documentCatalog.cosObject) {}.slots

    private fun PageReading.texts(): List<String> = words.map(PageWord::text)

    /** Un document d'une page de contenu [content], qui peut dessiner le formulaire [FORM] sous le nom `/F0`. */
    private fun page(content: String, more: String = "") = document(content, more = more)

    /**
     * Un formulaire, qui peut aussi servir de contenu, de [decoded] espaces : `RunLengthDecode` en rend 128 pour deux
     * octets, eux-mêmes écrits en hexadécimal. Deux filtres, donc un tampon entre les deux.
     */
    private fun blanks(decoded: Int) = form("8120".repeat(decoded / 128) + "80>", more = "/Filter [/ASCIIHexDecode /RunLengthDecode]")

    /** [count] opérateurs hors norme distincts, en lettres seules : PdfBox en arrête un au premier chiffre. */
    private fun strays(count: Int) = (1..count).joinToString(" ") { number ->
        number.toString().map { 'a' + it.digitToInt() }.joinToString("", prefix = "zz")
    }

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

    /** Le plafond de travail du document borne, ou la place libre ; ou ni l'un ni l'autre. */
    private val bounded get() = memory(TestOpenings.UNBOUNDED, Limit(LimitKind.WORKING_BYTES, WORKING_BYTES))
    private val narrow get() = memory(WORKING_BYTES, TestLimits.NO_WORKING_CEILING)
    private val roomy get() = memory(TestOpenings.UNBOUNDED, TestLimits.NO_WORKING_CEILING)

    private fun memory(overflowBytes: Long, ceiling: Limit) =
        PdfMemory(TestOpenings.scratchIn(owned), overflowBytes, ceiling, mainMemoryBytes = 0)

    private companion object {
        /** Les caractères de « abcd efg », espace comprise. */
        const val CEILING = 8
        const val DEPTH = 40

        /** Assez de tracés pour que le reste de la lecture ne compte plus, et ce que chacun peut allouer. */
        const val PATHS = 50_000
        const val BYTES_OF_A_PATH = 200

        /** Le plafond de la mémoire de travail, et ce qu'un formulaire y décode à chaque dessin. */
        const val WORKING_BYTES = 1024L * 1024
        const val DECODED_BYTES = 64 * 1024

        /** Le premier objet des fils d'article. */
        const val BEAD = 30
    }
}
