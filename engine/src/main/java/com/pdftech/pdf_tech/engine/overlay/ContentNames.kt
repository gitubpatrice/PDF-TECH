package com.pdftech.pdf_tech.engine.overlay

import com.tom_roush.pdfbox.cos.COSStream
import java.io.IOException
import java.io.InputStream

/**
 * Les noms que cite le contenu d'une apparence (D-062, D.4, point 6), relevés sans l'interpréter : tout ce qui suit une
 * barre oblique. Un nom pris dans une chaîne ou une image est en trop, et ne coûte que des octets au calque ; aucun ne
 * manque, hors ceux qu'un contenu écrit en `#xx`, que PDFium lirait et que l'on ne trouverait pas, et hors un dernier nom sans
 * rien derrière : aucun opérateur ne l'emploie.
 */
internal object ContentNames {
    /** Bien plus que les 127 octets de la norme ; au-delà, ce n'est pas un nom. */
    private const val MAX_NAME = 256
    private const val DELIMITERS = "()<>[]{}/%"

    /**
     * Ceux de [known] que cite [form]. Un contenu qui ne se décode pas jusqu'au bout donne ce qu'il a cité avant. [checkpoint]
     * se lit à chaque tampon.
     */
    fun of(form: COSStream, known: Set<String>, checkpoint: () -> Unit): Set<String> {
        val found = HashSet<String>()
        try {
            form.createInputStream().use { content -> scan(content, checkpoint) { if (it in known) found += it } }
        } catch (expected: IOException) {
            // Un filtre inconnu, des données abîmées : PDFium n'en dessinera pas plus.
        }
        return found
    }

    private inline fun scan(content: InputStream, checkpoint: () -> Unit, name: (String) -> Unit) {
        val bytes = ByteArray(DEFAULT_BUFFER_SIZE)
        val current = StringBuilder()
        var inName = false
        while (true) {
            checkpoint()
            val length = content.read(bytes)
            for (index in 0 until length) {
                val character = Char(bytes[index].toUByte().toInt())
                val ends = character <= ' ' || character in DELIMITERS
                if (inName && ends) name(current.toString())
                if (ends) {
                    inName = character == '/'
                    current.setLength(0)
                } else if (inName && current.length < MAX_NAME) {
                    current.append(character)
                }
            }
            if (length < 0) break
        }
    }
}
