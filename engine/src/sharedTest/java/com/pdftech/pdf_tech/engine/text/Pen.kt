package com.pdftech.pdf_tech.engine.text

import com.pdftech.pdf_tech.engine.contract.Point

/**
 * Écrit une ligne à partir de [lineStart] dans le sens [direction] (unitaire) : chaque caractère est un glyphe d'un
 * demi-corps de large, « » un glyphe d'espace. Les écarts se donnent en corps.
 */
internal class Pen(private val lineStart: Point, private val direction: Point = Point(1f, 0f)) {
    private val up = Point(-direction.y, direction.x)
    private var lineCount = 0
    var position = lineStart
        private set
    val glyphs = mutableListOf<Glyph>()

    fun write(text: String) = apply { text.forEach { glyph(it.toString()) } }

    /** Un seul glyphe de texte [text] : une ligature. */
    fun glyph(text: String) = apply {
        glyphs += Glyph(text, position, direction, up, SIZE, SIZE * WIDTH, ASCENT, DESCENT)
        move(along = WIDTH, across = 0f)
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

    private companion object {
        const val SIZE = 12f
        const val WIDTH = 0.5f
        const val ASCENT = 0.8f
        const val DESCENT = -0.2f
        const val LEADING = 1.2f
    }
}
