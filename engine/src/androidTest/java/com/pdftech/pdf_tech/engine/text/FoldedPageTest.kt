package com.pdftech.pdf_tech.engine.text

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.Point
import com.pdftech.pdf_tech.engine.contract.TextMatch
import org.junit.Test

/** Ce que trouve une recherche dans une page, et où (D-062, D.3) ; sur appareil, car ICU y est celui d'Android. */
class FoldedPageTest {
    private val pen = Pen(Point(100f, 700f))

    @Test
    fun anOccurrenceIsPlacedOnItsGlyphsWhateverTheirCase() {
        pen.write("un CHATON")

        assertThat(matches("Chat")).containsExactly(at(3..6))
    }

    /** Une ligature se trouve par ses lettres ; entamée, elle se montre entière. */
    @Test
    fun aLigatureIsFoundByItsLetters() {
        pen.write("a").glyph("\uFB01").write("n")

        assertThat(matches("afin")).containsExactly(at(0..2))
        assertThat(matches("in")).containsExactly(at(1..2))
        assertThat(matches("f")).containsExactly(at(1..1))
    }

    /** Un accent posé par un glyphe à part se compose avec sa lettre, comme dans la demande. */
    @Test
    fun anAccentWrittenApartBelongsToItsLetter() {
        pen.write("ge\u0301ne")

        assertThat(matches("gén")).containsExactly(at(0..3))
        assertThat(matches("é")).containsExactly(at(1..2))
        assertThat(matches("e")).containsExactly(at(4..4))
    }

    @Test
    fun accentsCount() {
        pen.write("élève")

        assertThat(matches("eleve")).isEmpty()
    }

    /** Une césure conditionnelle ne se voit pas : elle ne sépare rien, et n'est la place de rien. */
    @Test
    fun anInvisibleCharacterDoesNotHideAWord() {
        pen.write("in\u00ADfo")

        assertThat(matches("info")).containsExactly(at(0..4))
        assertThat(matches("fo")).containsExactly(at(3..4))
        assertThat(matches("in\u00ADfo")).containsExactly(at(0..4))
    }

    /** Une espace, plusieurs ou un saut de ligne : la même chose ; un quadrilatère par ligne touchée. */
    @Test
    fun wordsAreFoundAcrossTheEndOfALine() {
        pen.write("le chat  dort").newLine().write("ici").newLine().write("puis")

        assertThat(matches(" le\u00A0 chat dort ")).containsExactly(at(0..12))
        assertThat(matches("dort ici puis")).containsExactly(at(9..12, 13..15, 16..19))
        assertThat(matches("chatdort")).isEmpty()
    }

    @Test
    fun occurrencesDoNotOverlapAndStopAtTheirBound() {
        pen.write("aaaaa")

        assertThat(matches("aa")).containsExactly(at(0..1), at(2..3)).inOrder()
        assertThat(matches("a", atMost = 2)).containsExactly(at(0..0), at(1..1)).inOrder()
    }

    /** Une page que Pivoter a mise de côté : l'occurrence suit le sens du texte. */
    @Test
    fun anOccurrenceFollowsTheDirectionOfItsText() {
        val upwards = Pen(Point(300f, 100f), direction = Point(0f, 1f)).write("un chat")

        val found = FoldedPage(WordBreaker.words(upwards.glyphs)) {}.matches("chat", Int.MAX_VALUE) {}

        assertThat(found).containsExactly(TextMatch(listOf(spanOf(upwards.glyphs[3], upwards.glyphs[6]))))
    }

    @Test
    fun theCheckpointIsReadAtEachWordAndAtEachOccurrence() {
        pen.write("abab ab ab")
        var words = 0
        var occurrences = 0

        FoldedPage(WordBreaker.words(pen.glyphs)) { words++ }.matches("ab", Int.MAX_VALUE) { occurrences++ }

        assertThat(words).isEqualTo(3)
        assertThat(occurrences).isEqualTo(4)
    }

    /**
     * Des mots invisibles, chacun sur sa ligne, entre deux mots d'une demande : ils ne font ni ligne ni place, sinon un
     * fichier gonflerait chaque occurrence de centaines de quadrilatères.
     */
    @Test
    fun invisibleWordsAddNothingToAnOccurrence() {
        pen.write("un").newLine().write("\u00AD").newLine().write("\u00AD").newLine().write("chat")

        assertThat(matches("un chat")).containsExactly(at(0..1, 4..7))
    }

    @Test
    fun anOccurrenceCarriesABoundedNumberOfLines() {
        repeat(FoldedPage.MAX_QUADS + 1) { pen.write("a").newLine() }

        val query = List(FoldedPage.MAX_QUADS + 1) { "a" }.joinToString(" ")

        assertThat(matches(query).single().quads).hasSize(FoldedPage.MAX_QUADS)
    }

    @Test
    fun aQueryOfNothingVisibleFoldsToNothing() {
        listOf("", "  ", "\u00A0\n", "\u00AD").forEach { assertThat(FoldedPage.foldedQuery(it)).isEmpty() }
    }

    private fun matches(query: String, atMost: Int = Int.MAX_VALUE): List<TextMatch> =
        FoldedPage(WordBreaker.words(pen.glyphs)) {}.matches(FoldedPage.foldedQuery(query), atMost) {}

    /** L'occurrence que portent les glyphes de chacun de [lines], une ligne après l'autre. */
    private fun at(vararg lines: IntRange) = TextMatch(lines.map { spanOf(pen.glyphs[it.first], pen.glyphs[it.last]) })
}
