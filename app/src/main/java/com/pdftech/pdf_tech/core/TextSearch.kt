package com.pdftech.pdf_tech.core

import java.text.Normalizer
import java.util.Locale

private val MARKS = Regex("\\p{Mn}+")

/** Vrai si ce texte contient [searched], sans tenir compte de la casse ni des accents (D-066, D4). */
fun String.holds(searched: String): Boolean = searched.trim().folded() in folded()

private fun String.folded(): String =
    Normalizer.normalize(this, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT)
