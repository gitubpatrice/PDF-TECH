package com.pdftech.pdf_tech.engine.overlay

import com.pdftech.pdf_tech.engine.document.ContentFilters
import com.pdftech.pdf_tech.engine.document.meansOutOfMemory
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.tom_roush.pdfbox.cos.COSStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/**
 * Les noms que cite le contenu d'une apparence (D-062, D.4, point 6), relevés sans l'interpréter : tout ce qui suit une
 * barre oblique. Un nom pris dans une chaîne ou une image est en trop, et ne coûte que des octets au calque ; aucun ne
 * manque, hors un dernier nom sans rien derrière : aucun opérateur ne l'emploie.
 */
internal object ContentNames {
    /** Bien plus que les 127 octets de la norme, même écrits en `#xx` ; au-delà, ce n'est pas un nom. */
    private const val MAX_NAME = 512
    private const val HEX = 16
    private const val HEX_DIGITS = 2
    private val WINDOWS_1252 = Charset.forName("windows-1252")
    private const val DELIMITERS = "()<>[]{}/%"

    /**
     * Ceux de [known] que cite [form]. Un contenu qui ne se décode pas, ou pas sans danger ([ContentFilters]), n'en cite aucun.
     * [checkpoint] se lit à chaque tampon.
     */
    // TooGenericExceptionCaught : ce que lève PdfBox sur un contenu hostile (R-22) ; l'annulation et le tas épuisé repartent.
    @Suppress("TooGenericExceptionCaught")
    fun of(form: COSStream, known: Set<String>, checkpoint: () -> Unit): Set<String> {
        val found = HashSet<String>()
        if (!ContentFilters.areBounded(form)) return found
        try {
            form.createInputStream().use { content ->
                scan(content, checkpoint) { written -> nameOf(written).let { if (it in known) found += it } }
            }
        } catch (cancelled: JobCancelledException) {
            throw cancelled
        } catch (damaged: Exception) {
            // Des données abîmées : PDFium n'en dessinera pas plus.
            if (damaged.meansOutOfMemory()) throw damaged
        }
        return found
    }

    /**
     * Le nom que PdfBox lit de [written], un caractère par octet : ses `#xx` décodés, puis en UTF-8, ou en Windows-1252 si ce
     * n'en est pas (`BaseParser.parseCOSName`). [known] vient de lui.
     */
    private fun nameOf(written: String): String {
        if (written.all { it != '#' && it <= '~' }) return written
        val bytes = ByteArrayOutputStream()
        var index = 0
        while (index < written.length) {
            val coded = if (written[index] == '#') hexAt(written, index + 1) else null
            bytes.write(coded ?: written[index].code)
            index += if (coded == null) 1 else 1 + HEX_DIGITS
        }
        return try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        } catch (expected: CharacterCodingException) {
            String(bytes.toByteArray(), WINDOWS_1252)
        }
    }

    /** L'octet qu'écrivent les deux chiffres hexadécimaux de [written] à partir de [start] ; nul si ce n'en est pas. */
    private fun hexAt(written: String, start: Int): Int? =
        written.substring(start, minOf(start + HEX_DIGITS, written.length))
            .takeIf { digits -> digits.length == HEX_DIGITS && digits.all { it.digitToIntOrNull(HEX) != null } }
            ?.toInt(HEX)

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
