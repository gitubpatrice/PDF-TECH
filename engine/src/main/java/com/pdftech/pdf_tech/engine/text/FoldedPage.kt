package com.pdftech.pdf_tech.engine.text

import android.icu.text.Normalizer2
import com.pdftech.pdf_tech.engine.contract.Quad
import com.pdftech.pdf_tech.engine.contract.TextMatch

/**
 * Le texte d'une page, plié pour la recherche (D-062, D.3) : sans casse, ligatures et formes de compatibilité défaites,
 * caractères invisibles ôtés (`NFKC_Casefold` d'ICU), une espace entre deux mots, qu'une ligne les sépare ou non.
 *
 * Il se plie par groupes de glyphes, coupés là où la normalisation le permet : un accent posé par un glyphe à part se compose
 * avec sa lettre. Chaque groupe garde ses glyphes, d'où la place d'une occurrence. Un mot tout entier invisible n'y est pas :
 * il ne fait ni ligne ni place. [checkpoint] se lit à chaque mot, le pliage d'un seul étant borné ([WordBreaker.MAX_WORD]).
 */
internal class FoldedPage(words: List<PlacedWord>, checkpoint: () -> Unit) {
    private val glyphs = mutableListOf<Glyph>()

    /**
     * Une `String`, pas le `StringBuilder` : sous Android 14, rempli caractère par caractère, son `indexOf` ne trouve pas
     * « café » dans « un café ».
     */
    private val text: String

    // Un groupe par rang : son premier glyphe, et son premier caractère dans [text].
    private val firstGlyphs = IntArray(words.sumOf { it.glyphs.size })
    private val offsets = IntArray(firstGlyphs.size)
    private var groups = 0

    /** Les glyphes qui commencent une ligne. */
    private val lineStarts = mutableSetOf<Int>()

    init {
        val folded = StringBuilder()
        var startsLine = false
        words.forEach { word ->
            checkpoint()
            val parts = groupsOf(word.glyphs).map { it to folding.normalize(it.joinToString("", transform = Glyph::text)) }
            // Le mot invisible qui commence une ligne en laisse le début au suivant.
            startsLine = startsLine || word.startsLine
            if (parts.all { (_, text) -> text.isEmpty() }) return@forEach
            if (startsLine) lineStarts += glyphs.size
            startsLine = false
            if (folded.isNotEmpty()) folded.appendSqueezed(" ")
            parts.forEach { (group, text) ->
                firstGlyphs[groups] = glyphs.size
                offsets[groups++] = folded.length
                folded.appendSqueezed(text)
                glyphs += group
            }
        }
        text = folded.toString()
    }

    /**
     * Les [atMost] premières occurrences de [query], déjà pliée ([foldedQuery]) et pas vide, dans l'ordre de la page, sans
     * chevauchement. [checkpoint] se lit à chacune.
     */
    fun matches(query: String, atMost: Int, checkpoint: () -> Unit): List<TextMatch> =
        generateSequence(text.indexOf(query)) { text.indexOf(query, it + query.length) }
            .takeWhile { it >= 0 }
            .take(atMost)
            .map { start ->
                checkpoint()
                matchOf(firstGlyphs[groupAt(start)], lastGlyphOf(groupAt(start + query.length - 1)))
            }
            .toList()

    /** L'occurrence que portent les glyphes de [first] à [last] : un quadrilatère par ligne, [MAX_QUADS] au plus. */
    private fun matchOf(first: Int, last: Int): TextMatch {
        val starts = listOf(first) + (first + 1..last).filter(lineStarts::contains)
        val ends = starts.drop(1).map { it - 1 } + last
        val quads: List<Quad> = starts.zip(ends).take(MAX_QUADS).map { (start, end) -> spanOf(glyphs[start], glyphs[end]) }
        return TextMatch(quads)
    }

    /** Le groupe qui porte le caractère [offset] : le dernier commencé, un groupe d'invisibles n'en portant aucun. */
    private fun groupAt(offset: Int): Int {
        var low = 0
        var high = groups - 1
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (offsets[middle] <= offset) low = middle else high = middle - 1
        }
        return low
    }

    private fun lastGlyphOf(group: Int): Int = if (group + 1 < groups) firstGlyphs[group + 1] - 1 else glyphs.lastIndex

    companion object {
        /** Une occurrence qui touche plus de lignes ne vient que d'une demande faite exprès. */
        const val MAX_QUADS = 256

        private val folding = Normalizer2.getNFKCCasefoldInstance()

        /** [query] pliée comme une page, sans blanc à ses bouts ; vide, elle ne cherche rien. */
        fun foldedQuery(query: String): String =
            StringBuilder().appendSqueezed(folding.normalize(query)).trim().toString()

        /** [glyphs], coupés devant chacun de ceux dont le premier caractère ne se compose pas avec ce qui le précède. */
        private fun groupsOf(glyphs: List<Glyph>): List<List<Glyph>> {
            val groups = mutableListOf<MutableList<Glyph>>()
            glyphs.forEach { glyph ->
                if (groups.isEmpty() || folding.hasBoundaryBefore(glyph.text.codePointAt(0))) groups += mutableListOf<Glyph>()
                groups.last() += glyph
            }
            return groups
        }

        /** Ajoute [folded] à ce texte, les blancs qui se suivent réduits à une espace. */
        private fun StringBuilder.appendSqueezed(folded: String): StringBuilder = apply {
            folded.forEach { character ->
                if (!character.isWhitespace()) append(character) else if (!endsWith(' ')) append(' ')
            }
        }
    }
}
