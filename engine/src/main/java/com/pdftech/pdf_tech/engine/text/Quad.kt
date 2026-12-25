package com.pdftech.pdf_tech.engine.text

/** Un point en espace utilisateur, en points PDF (1/72 de pouce). */
internal data class Point(val x: Float, val y: Float) {
    val isFinite: Boolean get() = x.isFinite() && y.isFinite()
}

/**
 * Un quadrilatère dans l'ordre des `/QuadPoints` des annotations de balisage, tel qu'Acrobat et PdfBox le lisent : haut
 * gauche, haut droit, bas gauche, bas droit. « Haut » est le côté de l'ascendante du texte, quel que soit le sens de la
 * page.
 */
internal data class Quad(val upperLeft: Point, val upperRight: Point, val lowerLeft: Point, val lowerRight: Point) {
    val isFinite: Boolean get() = upperLeft.isFinite && upperRight.isFinite && lowerLeft.isFinite && lowerRight.isFinite
}
