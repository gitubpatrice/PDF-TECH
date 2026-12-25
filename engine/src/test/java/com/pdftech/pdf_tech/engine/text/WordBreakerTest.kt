package com.pdftech.pdf_tech.engine.text

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.PageWord
import com.pdftech.pdf_tech.engine.contract.Point
import org.junit.jupiter.api.Test
import kotlin.math.cos
import kotlin.math.sin

/** Le découpage en mots (D-029), sur des glyphes posés un à un. */
class WordBreakerTest {

    @Test
    fun `cuts at space glyphs`() {
        val glyphs = Pen(Point(100f, 700f)).write("Le chat  dort ").glyphs

        assertThat(texts(glyphs)).containsExactly("Le", "chat", "dort").inOrder()
    }

    @Test
    fun `cuts where a word space is left without a space glyph`() {
        val glyphs = Pen(Point(100f, 700f)).write("Le").skip(WORD_SPACE).write("chat").glyphs

        assertThat(texts(glyphs)).containsExactly("Le", "chat").inOrder()
    }

    @Test
    fun `keeps kerned letters together`() {
        val glyphs = Pen(Point(100f, 700f)).write("A").skip(-KERN).write("V").skip(KERN).write("ion").glyphs

        assertThat(texts(glyphs)).containsExactly("AVion")
    }

    @Test
    fun `cuts at the end of a line even without a space glyph`() {
        val glyphs = Pen(Point(100f, 700f)).write("fin").newLine().write("suite").glyphs

        assertThat(texts(glyphs)).containsExactly("fin", "suite").inOrder()
    }

    @Test
    fun `keeps a superscript in its word`() {
        val glyphs = Pen(Point(100f, 700f)).write("m").raise(SUPERSCRIPT).write("2").glyphs

        assertThat(texts(glyphs)).containsExactly("m2")
    }

    @Test
    fun `cuts where the text jumps back along its line`() {
        val glyphs = Pen(Point(100f, 700f)).write("abc").skip(-2f).write("de").glyphs

        assertThat(texts(glyphs)).containsExactly("abc", "de").inOrder()
    }

    @Test
    fun `cuts where the writing direction changes`() {
        val across = Pen(Point(100f, 700f)).write("ab")
        val upwards = Pen(across.position, direction = Point(0f, 1f)).write("cd")

        assertThat(texts(across.glyphs + upwards.glyphs)).containsExactly("ab", "cd").inOrder()
    }

    /** Le défaut de `PDFTextStripper` : sur une page tournée d'un quart de tour, il coupait « A ccents », « cœ ur ». */
    @Test
    fun `cuts a line the same way whatever its direction on the page`() {
        listOf(0, 90, 180, 270, 30, -15).forEach { degrees ->
            val angle = Math.toRadians(degrees.toDouble())
            val direction = Point(cos(angle).toFloat(), sin(angle).toFloat())

            val glyphs = Pen(Point(300f, 400f), direction)
                .write("Accents").skip(WORD_SPACE).write("cœ").skip(KERN).write("ur").write(" et").skip(-KERN).write("c")
                .newLine().write("suite")
                .glyphs

            assertWithMessage("à $degrees°").that(texts(glyphs)).containsExactly("Accents", "cœur", "etc", "suite").inOrder()
        }
    }

    @Test
    fun `covers a word from the start of its first glyph to the end of its last`() {
        val glyphs = Pen(Point(100f, 700f)).write("chat").glyphs

        val word = WordBreaker.words(glyphs).single()

        // 4 glyphes d'un demi-corps (6 pt), ascendante 0,8 et descendante -0,2 d'un corps de 12 pt.
        val expected = listOf(Point(100f, 709.6f), Point(124f, 709.6f), Point(100f, 697.6f), Point(124f, 697.6f))
        with(word.quad) { listOf(upperLeft, upperRight, lowerLeft, lowerRight) }.zip(expected).forEach { (actual, corner) ->
            assertThat(actual.x).isWithin(EPSILON).of(corner.x)
            assertThat(actual.y).isWithin(EPSILON).of(corner.y)
        }
    }

    @Test
    fun `says which words start a line`() {
        val glyphs = Pen(Point(100f, 700f)).write("un deux").skip(COLUMN).write("trois").newLine().write("quatre cinq").glyphs

        assertThat(lineStarts(glyphs)).containsExactly("un", "quatre").inOrder()
    }

    /** Un tableau écrit colonne après colonne : la seconde colonne remonte, et chaque mot y commence une ligne. */
    @Test
    fun `a word written behind the previous one starts a line`() {
        val glyphs = Pen(Point(100f, 700f)).write("abc").skip(-2f).write("de").glyphs

        assertThat(lineStarts(glyphs)).containsExactly("abc", "de").inOrder()
    }

    @Test
    fun `a glyph without text cuts like a blank and makes no word`() {
        val written = Pen(Point(100f, 700f)).write("ab").glyphs
        val mute = written.map { it.copy(text = "") }

        assertThat(texts(listOf(written[0], mute[0], written[1]))).containsExactly("a", "b").inOrder()
        assertThat(texts(mute)).isEmpty()
    }

    /** Un nombre du contenu peut déborder : une place infinie, ou une taille qui rend infini le coin du quadrilatère. */
    @Test
    fun `a glyph without a finite place cuts like a blank and makes no word`() {
        val written = Pen(Point(100f, 700f)).write("abc").glyphs
        listOf(
            written[1].copy(origin = Point(Float.NaN, 700f)),
            written[1].copy(origin = Point(100f, Float.POSITIVE_INFINITY)),
            written[1].copy(size = Float.MAX_VALUE, up = Point(0f, 2f)),
            written[1].copy(width = Float.NaN),
        ).forEach { lost ->
            assertWithMessage("$lost").that(texts(listOf(written[0], lost, written[2]))).containsExactly("a", "c").inOrder()
        }
    }

    /** Un mot sans fin ne tiendrait dans aucun envoi à l'appli : il se coupe entre deux glyphes, sur la même ligne. */
    @Test
    fun `a word without end is cut between two glyphs`() {
        val glyphs = Pen(Point(100f, 700f)).write("a".repeat(WordBreaker.MAX_WORD + 5)).glyphs

        assertThat(texts(glyphs).map(String::length)).containsExactly(WordBreaker.MAX_WORD, 5).inOrder()
        assertThat(lineStarts(glyphs)).hasSize(1)
    }

    /** PdfBox fusionne à une lettre tous les accents posés sur elle : un seul glyphe peut porter plus qu'un mot. */
    @Test
    fun `a glyph without end is cut, but never inside a surrogate pair`() {
        val glyph = Pen(Point(100f, 700f)).write("a").glyphs.single()
        val emoji = "\uD83D\uDE00"

        val whole = texts(listOf(glyph.copy(text = "e" + "\u0301".repeat(WordBreaker.MAX_WORD)))).single()
        val paired = texts(listOf(glyph.copy(text = "a" + emoji.repeat(WordBreaker.MAX_WORD)))).single()

        assertThat(whole).hasLength(WordBreaker.MAX_WORD)
        assertThat(paired).isEqualTo("a" + emoji.repeat(WordBreaker.MAX_WORD / 2 - 1))
    }

    private fun texts(glyphs: List<Glyph>) = WordBreaker.words(glyphs).map(PageWord::text)

    private fun lineStarts(glyphs: List<Glyph>) = WordBreaker.words(glyphs).filter { it.startsLine }.map(PageWord::text)

    /**
     * Écrit une ligne à partir de [lineStart] dans le sens [direction] (unitaire) : chaque caractère est un glyphe d'un
     * demi-corps de large, « » un glyphe d'espace. Les écarts se donnent en corps.
     */
    private class Pen(private val lineStart: Point, private val direction: Point = Point(1f, 0f)) {
        private val up = Point(-direction.y, direction.x)
        private var lineCount = 0
        var position = lineStart
            private set
        val glyphs = mutableListOf<Glyph>()

        fun write(text: String) = apply {
            text.forEach { character ->
                glyphs += Glyph(character.toString(), position, direction, up, SIZE, SIZE * WIDTH, ASCENT, DESCENT)
                move(along = WIDTH, across = 0f)
            }
        }

        fun skip(ems: Float) = apply { move(along = ems, across = 0f) }

        fun raise(ems: Float) = apply { move(along = 0f, across = ems) }

        fun newLine() = apply {
            lineCount++
            position = lineStart
            move(along = 0f, across = -LEADING * lineCount)
        }

        private fun move(along: Float, across: Float) {
            position = Point(
                position.x + (direction.x * along + up.x * across) * SIZE,
                position.y + (direction.y * along + up.y * across) * SIZE,
            )
        }
    }

    private companion object {
        const val SIZE = 12f
        const val WIDTH = 0.5f
        const val ASCENT = 0.8f
        const val DESCENT = -0.2f
        const val LEADING = 1.2f
        const val EPSILON = 1e-3f

        /** Valeurs typographiques usuelles, en corps : l'espace de Helvetica, un crénage, un exposant. */
        const val WORD_SPACE = 0.278f
        const val KERN = 0.08f
        const val SUPERSCRIPT = 0.33f

        /** La colonne voisine d'un tableau, sur la même ligne. */
        const val COLUMN = 20f
    }
}
