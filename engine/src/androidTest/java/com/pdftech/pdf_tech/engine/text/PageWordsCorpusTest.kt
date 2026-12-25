package com.pdftech.pdf_tech.engine.text

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.PageWord
import com.pdftech.pdf_tech.engine.contract.Point
import com.pdftech.pdf_tech.engine.contract.Quad
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.PageTree
import com.pdftech.pdf_tech.engine.document.PdfBoxSetup
import com.pdftech.pdf_tech.engine.document.TestOpenings
import com.pdftech.pdf_tech.engine.document.objects
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.text.Normalizer
import kotlin.math.hypot

/**
 * Les mots de chaque page du corpus versionné contre PDFium (`corpus/texte.json`, D-062, D.1) : dans l'ordre, ils portent
 * exactement les caractères qu'il voit, et le centre de chaque caractère tombe dans le quadrilatère de son mot. Aucune
 * n'est dite incomplète. Un écart d'ordre ne s'admet que nommé ([REORDERED]) : la page se juge alors par les places seules.
 */
class PageWordsCorpusTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val owned = File(instrumentation.targetContext.noBackupFilesDir, "page-words-corpus")

    @Before
    fun setUp() {
        PdfBoxSetup.init(instrumentation.targetContext)
        owned.deleteRecursively()
        owned.mkdirs()
    }

    @After
    fun tearDown() {
        owned.deleteRecursively()
    }

    @Test
    fun everyPageCarriesTheWordsPdfiumSees() {
        val oracle = JSONObject(instrumentation.context.assets.open("texte.json").use { String(it.readBytes()) })
            .getJSONObject("files")
        val names = oracle.keys().asSequence().toList()
        // Un oracle vide, ou presque, passerait sans rien prouver.
        assertThat(names.size).isAtLeast(FILES_AT_LEAST)

        val problems = names.flatMap { name -> problemsOf(name, oracle.getJSONArray(name)) }

        assertWithMessage(problems.take(SHOWN).joinToString("\n")).that(problems.size).isEqualTo(0)
    }

    /** Ce qui sépare les pages de [name] de l'oracle [expected] ; aucune si tout s'accorde. */
    private fun problemsOf(name: String, expected: JSONArray): List<String> =
        TestOpenings.opened(Corpus.file(name), owned).use { opened ->
            val reader = PageWords(opened, maxCharacters = Int.MAX_VALUE)
            val slots = PageTree.of(opened.document.documentCatalog.cosObject) {}.slots
            assertWithMessage(name).that(slots).hasSize(expected.length())
            slots.zip(expected.objects()).flatMapIndexed { index, (slot, page) ->
                val label = "$name, page ${index + 1}"
                val reading = reader.of(slot) {}
                val missing = if (reading.isComplete) emptyList() else listOf("lecture incomplète")
                // Rien de ce que la première lecture a rendu, tampons ou polices du cache, ne manque à la seconde.
                val again = if (reader.of(slot) {}.words == reading.words) emptyList() else listOf("relue autrement")
                val differences = differences(reading.words, page, inOrder = label !in REORDERED)
                (missing + again + unfound(reading.placed) + differences).map { "$label : $it" }
            }
        }

    /**
     * Les mots de la page que la recherche n'y retrouve pas à leur place (D-062, D.3). Un mot dont le début répète la fin
     * (« papa ») peut se trouver décalé, les occurrences ne se chevauchant pas : il ne se juge pas.
     */
    private fun unfound(words: List<PlacedWord>): List<String> {
        val page = FoldedPage(words) {}
        return words.map(PlacedWord::word).distinctBy(PageWord::text).filterNot { word ->
            val query = FoldedPage.foldedQuery(word.text)
            query.isEmpty() || (1 until query.length).any { query.endsWith(query.take(it)) } ||
                page.matches(query, Int.MAX_VALUE) {}.any { it.quads == listOf(word.quad) }
        }.map { "« ${it.text} » introuvable à sa place" }
    }

    private fun differences(words: List<PageWord>, page: JSONObject, inOrder: Boolean): List<String> {
        val read = words.flatMap { word -> visible(word.text).map { it to word } }
        val seen = seenBy(page).let { if (inOrder) it else placedLike(read, it) }
        val text = read.map { it.first }.joinToString("")
        val expected = seen.map { it.first }.joinToString("")
        if (text != expected) {
            val at = text.commonPrefixWith(expected).length
            return listOf("« ${text.around(at)} », PDFium voit « ${expected.around(at)} »")
        }
        return read.zip(seen).filterNot { (ours, theirs) -> ours.second.quad.holds(theirs.second) }
            .map { (ours, theirs) -> "« ${ours.first} » de « ${ours.second.text} » est en ${theirs.second}, pas dans ${ours.second.quad}" }
    }

    /**
     * [seen] dans l'ordre de [read] : à chaque caractère lu, le premier de même texte que porte son mot, chacun pris une
     * fois. Ce qui ne trouve pas sa place reste à la fin, et se voit.
     */
    private fun placedLike(read: List<Pair<Char, PageWord>>, seen: List<Pair<Char, Point>>): List<Pair<Char, Point>> {
        val left = seen.toMutableList()
        val placed = read.mapNotNull { (character, word) ->
            left.firstOrNull { it.first == character && word.quad.holds(it.second) }?.also(left::remove)
        }
        return placed + left
    }

    /** Les caractères que PDFium voit sur [page], dépliés, chacun avec le centre de celui dont il vient. */
    private fun seenBy(page: JSONObject): List<Pair<Char, Point>> {
        val centres = page.getJSONArray("at")
        return page.getString("text").flatMapIndexed { index, character ->
            val centre = Point(centres.getInt(2 * index) / TENTHS, centres.getInt(2 * index + 1) / TENTHS)
            visible(character.toString()).map { it to centre }
        }
    }

    /** [text], ses ligatures dépliées et ses blancs retirés : la forme où deux lecteurs s'accordent. */
    private fun visible(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC).filterNot(Char::isWhitespace).toList()

    private fun String.around(at: Int) = substring((at - CONTEXT).coerceAtLeast(0), (at + CONTEXT).coerceAtMost(length))

    /** [point] est dans ce quadrilatère, à [TOLERANCE] près, mesuré dans son repère : un mot tourné se juge comme un droit. */
    private fun Quad.holds(point: Point): Boolean =
        point.isAlong(upperLeft, upperRight) && point.isAlong(upperLeft, lowerLeft)

    private fun Point.isAlong(from: Point, to: Point): Boolean {
        val length = hypot(to.x - from.x, to.y - from.y)
        val along = ((x - from.x) * (to.x - from.x) + (y - from.y) * (to.y - from.y)) / length
        return along in -TOLERANCE..length + TOLERANCE
    }

    private companion object {
        /**
         * Tournée d'un demi-tour : PDFium y range les morceaux d'une ligne par leur place à l'écran, et la lit à rebours
         * (« Un espace insécable la page 3 et lien interne vers… »). Le moteur garde l'ordre du contenu, qui se lit.
         */
        val REORDERED = setOf("rotation-crop.pdf, page 2")

        /** Les fichiers de l'oracle à son écriture : il ne doit que grandir. */
        const val FILES_AT_LEAST = 42

        /** Un demi-point, la règle écrite avant la mesure. */
        const val TOLERANCE = 0.5f
        const val TENTHS = 10f
        const val CONTEXT = 12
        const val SHOWN = 20
    }
}
