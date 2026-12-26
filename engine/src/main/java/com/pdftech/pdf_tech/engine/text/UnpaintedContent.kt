package com.pdftech.pdf_tech.engine.text

import java.io.BufferedInputStream
import java.io.InputStream

/**
 * Le contenu [content] d'une page ou d'un formulaire, sans les tracés ni les couleurs qu'il peint : le texte n'en fait rien, et
 * PdfBox fait un `BigDecimal` de chacun de leurs nombres. Un graphique de 350 000 opérateurs se lisait ainsi en 25 s sur le
 * S9, dont 86 % à convertir ces nombres (D-062, D.4.2).
 *
 * Rien n'est analysé ici, ni chaîne ni image : le lecteur de PdfBox sait où il en est (bytecode relu par `javap`). Quand
 * [operators] a compté UN opérateur depuis la dernière lecture, celle-ci était le caractère que PdfBox lit d'avance pour le
 * finir ; si c'est un blanc, ce qui suit commence un jeton, et aucun opérande n'attend. Des nombres jusqu'à un opérateur de
 * [PAINTING] se passent alors, autant de fois qu'il y en a ; tout le reste est rendu tel quel. [checkpoint] se lit à chaque
 * opérateur passé.
 *
 * Une image en ligne ne fait pas exception : pour en trouver la fin, PdfBox lit d'avance dix octets, mais ne l'admet
 * (`hasNoFollowingBinData`) que s'ils ne portent que des blancs, ou `Q`, `EMC` ou `S` et un blanc, qu'il exécute avant de lire
 * la suite, ou s'ils finissent dans un premier jeton. Le compte a alors avancé de deux, ou le dernier octet n'est pas un blanc,
 * ou un jeton commence bien.
 */
internal class UnpaintedContent(
    content: InputStream,
    private val operators: ExecutedOperators,
    private val checkpoint: () -> Unit,
) : InputStream() {
    private val source = BufferedInputStream(content)

    /** Le compte des opérateurs à la dernière lecture : le début du contenu commence un jeton, comme après un opérateur. */
    private var seen = operators.count - 1
    private var last = ' '.code

    override fun read(): Int {
        val executed = operators.count - seen
        seen = operators.count
        if (executed == 1 && isBlank(last)) while (skipsOne()) checkpoint()
        return source.read().also { last = it }
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int = source.read(bytes, offset, length).also { count ->
        if (count > 0) last = bytes[offset + count - 1].toInt()
    }

    override fun close() = source.close()

    /** Passe des nombres et leur opérateur, si c'en est un de [PAINTING], jusqu'au blanc qui le suit ; sinon, ne passe rien. */
    private fun skipsOne(): Boolean {
        source.mark(MAX_BYTES)
        var next = source.read()
        var count = 1
        while (count < MAX_BYTES && (isBlank(next) || next.toChar() in NUMBER)) {
            next = source.read()
            count++
        }
        val name = StringBuilder(LONGEST)
        while (count < MAX_BYTES && name.length < LONGEST && isInWord(next)) {
            name.append(next.toChar())
            next = source.read()
            count++
        }
        val isPainting = isBlank(next) && name.toString() in PAINTING
        if (!isPainting) source.reset()
        return isPainting
    }

    private fun isInWord(byte: Int) = byte >= 0 && !isBlank(byte)

    /** Un blanc de la norme (ISO 32000-1, §7.2.2). */
    private fun isBlank(byte: Int) = byte == ' '.code || byte in '\t'.code..'\r'.code && byte != VERTICAL_TAB || byte == 0

    private companion object {
        /**
         * Les opérateurs de tracé, de coupe et de couleur dont les opérandes ne sont que des nombres : `PDFTextStripper` n'en
         * exécute aucun.
         */
        val PAINTING = setOf(
            "m", "l", "c", "v", "y", "h", "re",
            "S", "s", "f", "F", "f*", "B", "B*", "b", "b*", "n", "W", "W*",
            "g", "G", "rg", "RG", "k", "K", "sc", "SC", "scn", "SCN", "w",
        )
        const val LONGEST = 3
        const val NUMBER = "0123456789.+-"
        const val VERTICAL_TAB = 11

        /** Bien plus que les six nombres d'une courbe ; au-delà, PdfBox lit lui-même. */
        const val MAX_BYTES = 512
    }
}

/** Le compte des opérateurs qu'un lecteur de contenu a exécutés, formulaires compris. */
internal class ExecutedOperators {
    var count = 0
        private set

    /** Un opérateur s'exécute. */
    fun add() {
        count++
    }
}
