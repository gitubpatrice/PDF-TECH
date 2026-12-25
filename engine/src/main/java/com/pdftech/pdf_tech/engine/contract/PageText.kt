package com.pdftech.pdf_tech.engine.contract

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/** Un point en espace utilisateur, en points PDF (1/72 de pouce). */
@Parcelize
public data class Point(val x: Float, val y: Float) : Parcelable {
    internal val isFinite: Boolean get() = x.isFinite() && y.isFinite()
}

/**
 * Un quadrilatère dans l'ordre des `/QuadPoints` des annotations de balisage, tel qu'Acrobat et PdfBox le lisent : haut
 * gauche, haut droit, bas gauche, bas droit. « Haut » est le côté de l'ascendante du texte, quel que soit le sens de la
 * page.
 */
@Parcelize
public data class Quad(
    val upperLeft: Point,
    val upperRight: Point,
    val lowerLeft: Point,
    val lowerRight: Point,
) : Parcelable {
    internal val isFinite: Boolean
        get() = upperLeft.isFinite && upperRight.isFinite && lowerLeft.isFinite && lowerRight.isFinite
}

/**
 * Un mot de la page, jamais vide, et le quadrilatère qui le couvre, en espace utilisateur (celui des annotations).
 * [startsLine] : il ne prolonge pas la ligne du mot d'avant ; une espace les sépare sinon.
 */
@Parcelize
public data class PageWord(val text: String, val quad: Quad, val startsLine: Boolean) : Parcelable

/** Le texte d'une page, que rend [Session.text]. */
public sealed interface PageText {
    /**
     * Ses mots, dans l'ordre du contenu. [isComplete] est faux si la page est abîmée, ou plus chargée que le téléphone n'en
     * peut tenir : il en manque, et qui les emploie le dit.
     */
    public class Read(public val words: List<PageWord>, public val isComplete: Boolean) : PageText

    /** Le moteur n'a pas pu lire : [Failure.StorageFull] tant que la session dure, ou une erreur du moteur. */
    public data class Failed(val failure: Failure) : PageText

    /**
     * La session ne lit pas le texte : elle ne fait que rendre, ou elle a fini. [Session.state] dit pourquoi, parfois un
     * instant après : les deux nouvelles arrivent de `:pdf` par deux chemins que rien n'ordonne.
     */
    public data object Unavailable : PageText
}
