package com.pdftech.pdf_tech.engine.text

import kotlin.math.abs
import kotlin.math.max

/**
 * Un mot de la page, jamais vide, et le quadrilatère qui le couvre, en espace utilisateur (celui des annotations).
 * [startsLine] : il ne prolonge pas la ligne du mot d'avant ; une espace les sépare sinon.
 */
internal data class PageWord(val text: String, val quad: Quad, val startsLine: Boolean)

/**
 * Coupe en mots les glyphes d'une page, pris dans l'ordre du contenu (D-029).
 *
 * Un mot s'arrête à un glyphe blanc, ou quand le glyphe suivant ne le prolonge pas : autre sens d'écriture, autre ligne,
 * retour en arrière, ou écart d'une espace sans glyphe d'espace (TeX et bien des générateurs espacent les mots ainsi).
 * Tout se mesure dans le repère du glyphe précédent, jamais dans celui de la page affichée : un texte que `/Rotate` met
 * de côté se coupe comme un texte droit. `PDFTextStripper`, lui, coupe n'importe où sur une page tournée d'un quart de
 * tour, ce que produit Pivoter.
 */
internal object WordBreaker {
    fun words(glyphs: List<Glyph>): List<PageWord> {
        val words = mutableListOf<PageWord>()
        val word = mutableListOf<Glyph>()
        var length = 0
        var before: Glyph? = null
        fun closeWord() {
            if (word.isEmpty()) return
            words += wordOf(word, startsLine = before?.let { !reaches(it, word.first(), ANYWHERE_AHEAD) } ?: true)
            before = word.last()
            word.clear()
            length = 0
        }
        glyphs.forEach { glyph ->
            if (glyph.isBlank || (word.isNotEmpty() && !reaches(word.last(), glyph, WORD_GAP))) closeWord()
            if (length + glyph.text.length > MAX_WORD) closeWord()
            if (!glyph.isBlank) {
                word += glyph
                length += glyph.text.length
            }
        }
        closeWord()
        return words
    }

    /** [next] suit [previous] sur la même ligne, à [farthest] corps de lui au plus. */
    private fun reaches(previous: Glyph, next: Glyph, farthest: Float): Boolean {
        val dx = next.origin.x - previous.origin.x
        val dy = next.origin.y - previous.origin.y
        val gap = dx * previous.advance.x + dy * previous.advance.y - previous.width
        val shift = previous.advance.x * dy - previous.advance.y * dx
        val size = max(previous.size, next.size)
        return dot(previous.advance, next.advance) >= SAME_DIRECTION &&
            abs(shift) <= LINE_SHIFT * size &&
            gap in -BACKTRACK * size..farthest * size
    }

    private fun wordOf(glyphs: List<Glyph>, startsLine: Boolean): PageWord {
        val first = glyphs.first().quad
        val last = glyphs.last().quad
        return PageWord(
            text = bounded(glyphs.joinToString("") { it.text }),
            quad = Quad(first.upperLeft, last.upperRight, first.lowerLeft, last.lowerRight),
            startsLine = startsLine,
        )
    }

    /** Les [MAX_WORD] premiers caractères de [text], sans séparer une paire de substitution. */
    private fun bounded(text: String): String = when {
        text.length <= MAX_WORD -> text
        text[MAX_WORD - 1].isHighSurrogate() -> text.take(MAX_WORD - 1)
        else -> text.take(MAX_WORD)
    }

    private fun dot(a: Point, b: Point) = a.x * b.x + a.y * b.y

    /**
     * En caractères. Rien de réel n'en approche, et un mot doit tenir dans un envoi à l'appli : au-delà, il se coupe entre
     * deux glyphes. Un seul glyphe peut les dépasser, PdfBox y fusionnant tous les accents posés sur lui : son texte
     * s'arrête alors là.
     */
    const val MAX_WORD = 4096

    /** Cosinus de 20° : au-delà, le texte a changé de sens (mot tourné, légende verticale). */
    private const val SAME_DIRECTION = 0.94f

    /** En corps, en travers de la ligne : un exposant (vers 0,33) reste dans le mot, la ligne suivante (≥ 1) non. */
    private const val LINE_SHIFT = 0.5f

    /** En corps, le long de la ligne : plus que l'approche et le crénage, moins qu'une espace (0,25 à 0,33). */
    private const val WORD_GAP = 0.15f

    /** En corps : un crénage négatif reste dans le mot, un vrai retour en arrière l'arrête. */
    private const val BACKTRACK = 0.5f

    /** La même ligne, aussi loin que ce soit : une tabulation, la colonne voisine d'un tableau. */
    private const val ANYWHERE_AHEAD = Float.MAX_VALUE
}
