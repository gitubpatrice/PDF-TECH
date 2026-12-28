package com.pdftech.pdf_tech.data.legacy

private const val HASH_BITS = 0x3FFFFFFF

/**
 * `String.hashCode` de la VM Dart : la 1.x range la dernière page lue sous ce hachage du chemin, jamais sous le chemin.
 * Jenkins « one-at-a-time » sur les unités UTF-16, finalisé, réduit à 30 bits, 0 remplacé par 1. Vérifié sur 820 vecteurs,
 * et sur les données d'une vraie 1.13.7 (P4).
 */
@Suppress("MagicNumber") // Les décalages de l'algorithme : leur donner un nom ne dirait rien de plus.
internal fun dartHashOf(text: String): Int {
    var hash = 0
    for (unit in text) {
        hash += unit.code
        hash += hash shl 10
        hash = hash xor (hash ushr 6)
    }
    hash += hash shl 3
    hash = hash xor (hash ushr 11)
    hash += hash shl 15
    hash = hash and HASH_BITS
    return if (hash == 0) 1 else hash
}
