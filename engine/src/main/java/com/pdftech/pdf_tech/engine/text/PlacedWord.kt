package com.pdftech.pdf_tech.engine.text

import com.pdftech.pdf_tech.engine.contract.PageWord
import com.pdftech.pdf_tech.engine.contract.Quad

/**
 * Un mot de la page, jamais vide, de [WordBreaker.MAX_WORD] caractères au plus, et ses [glyphs] : une occurrence de recherche
 * se place à leur finesse. [startsLine] : il ne prolonge pas la ligne du mot d'avant.
 */
internal class PlacedWord(val glyphs: List<Glyph>, val startsLine: Boolean) {
    /** Ce mot tel que l'appli le reçoit. */
    val word: PageWord
        get() = PageWord(glyphs.joinToString("") { it.text }, spanOf(glyphs.first(), glyphs.last()), startsLine)
}

/** Le quadrilatère de [first] à [last], deux glyphes d'une même ligne. */
internal fun spanOf(first: Glyph, last: Glyph): Quad {
    val start = first.quad
    val end = last.quad
    return Quad(start.upperLeft, end.upperRight, start.lowerLeft, end.lowerRight)
}
