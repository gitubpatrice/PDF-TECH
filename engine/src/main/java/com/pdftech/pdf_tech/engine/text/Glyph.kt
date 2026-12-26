package com.pdftech.pdf_tech.engine.text

import com.pdftech.pdf_tech.engine.contract.Point
import com.pdftech.pdf_tech.engine.contract.Quad

/**
 * Un glyphe posé sur la page, en espace utilisateur.
 *
 * [origin] est son point sur la ligne de base ; [advance] (le sens du texte) et [up] (vers l'ascendante) sont des
 * vecteurs unitaires ; [size] est le corps et [width] l'avance, en points ; [ascent] et [descent] sont en fraction du
 * corps (la descendante est négative).
 */
internal data class Glyph(
    val text: String,
    val origin: Point,
    val advance: Point,
    val up: Point,
    val size: Float,
    val width: Float,
    val ascent: Float,
    val descent: Float,
) {
    /**
     * Rien qui fasse un mot : une espace, un glyphe dont PdfBox ne connaît pas le texte, ou un glyphe que le contenu pose
     * à une place infinie ou qui n'est pas un nombre. Aucun lecteur ne montre ce dernier, et rien ne s'y surligne.
     */
    val isBlank: Boolean get() = text.isBlank() || !quad.isFinite

    /** De la descendante à l'ascendante, sur l'avance du glyphe. */
    val quad: Quad
        get() = Quad(
            upperLeft = at(along = 0f, across = ascent),
            upperRight = at(along = width, across = ascent),
            lowerLeft = at(along = 0f, across = descent),
            lowerRight = at(along = width, across = descent),
        )

    /** Le point à [along] points de l'origine dans le sens du texte, et à [across] corps vers l'ascendante. */
    private fun at(along: Float, across: Float) = Point(
        origin.x + advance.x * along + up.x * across * size,
        origin.y + advance.y * along + up.y * across * size,
    )
}
