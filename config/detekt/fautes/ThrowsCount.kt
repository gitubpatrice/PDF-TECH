// attendu : ThrowsCount
// Trois `throw` dans une fonction (R-11).

import java.io.IOException

fun check(pages: Int, size: Long, name: String) {
    if (pages < 1) throw IOException("pages")
    if (size < 1) throw IOException("taille")
    if (name.isEmpty()) throw IOException("nom")
}
