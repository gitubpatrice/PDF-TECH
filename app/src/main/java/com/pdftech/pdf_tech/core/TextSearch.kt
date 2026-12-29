package com.pdftech.pdf_tech.core

import java.text.Normalizer
import java.util.Locale

private val MARKS = Regex("\\p{Mn}+")

/** Ce que l'utilisateur cherche, sans tenir compte de la casse ni des accents (D-066, D4) ; plié une fois pour toute une liste. */
class TextSearch(searched: String) {
    private val folded = searched.trim().folded()

    /** Vrai aussi si rien n'est cherché. */
    fun isIn(text: String): Boolean = folded.isEmpty() || folded in text.folded()

    private fun String.folded(): String =
        Normalizer.normalize(this, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT)
}

/** Vrai si ce texte contient [searched] ([TextSearch]). */
fun String.holds(searched: String): Boolean = TextSearch(searched).isIn(this)
