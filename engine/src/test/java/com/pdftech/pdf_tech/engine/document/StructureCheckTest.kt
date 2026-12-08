package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** Des PDF écrits à la main, réduits à leur chaîne de références croisées (les entrées des tables ne sont pas lues). */
class StructureCheckTest {

    @Test
    fun `accepts a table designated by the last startxref`() {
        assertThat(sound(HEADER + table(), at = HEADER.length)).isTrue()
    }

    @Test
    fun `refuses a startxref that misses its table`() {
        assertThat(sound(HEADER + table(), at = HEADER.length + 17)).isFalse()
        assertThat(sound(HEADER + table(), at = HEADER.length - 3)).isFalse()
    }

    @Test
    fun `refuses a startxref beyond the end, or missing`() {
        assertThat(sound(HEADER + table(), at = 100_000)).isFalse()
        assertThat(isSound((HEADER + table() + "%%EOF\n").toByteArray(Charsets.ISO_8859_1))).isFalse()
    }

    @Test
    fun `tolerates blanks before the section, and some bytes after the end`() {
        val body = HEADER + "\n\n" + table()
        assertThat(sound(body, at = HEADER.length)).isTrue()
        assertThat(isSound(bytes(body, HEADER.length) + ByteArray(1000) { 'x'.code.toByte() })).isTrue()
    }

    @Test
    fun `follows each Prev of an incremental file`() {
        val first = HEADER + table()
        val second = first + "startxref\n${HEADER.length}\n%%EOF\n" + OBJECT_2
        val good = second + table(prev = HEADER.length.toLong())
        val wrong = second + table(prev = HEADER.length + 17L)

        assertThat(sound(good, at = second.length)).isTrue()
        assertThat(sound(wrong, at = second.length)).isFalse()
    }

    @Test
    fun `refuses a Prev that loops, lies outside the file, or is not a direct integer`() {
        val looping = HEADER + table(prev = HEADER.length.toLong())
        val indirect = HEADER + table(extra = " /Prev 7 0 R")
        val negative = HEADER + table(prev = -5)
        val beyond = HEADER + table(prev = 100_000)

        assertThat(sound(looping, at = HEADER.length)).isFalse()
        assertThat(sound(indirect, at = HEADER.length)).isFalse()
        assertThat(sound(negative, at = HEADER.length)).isFalse()
        assertThat(sound(beyond, at = HEADER.length)).isFalse()
    }

    @Test
    fun `accepts a cross-reference stream, and only that kind of object`() {
        val stream = HEADER + "5 0 obj\n<< /Type /XRef /Size 6 /W [1 2 1] /Length 0 >>\nstream\n\nendstream\nendobj\n"
        val other = HEADER + "5 0 obj\n<< /Type /ObjStm /N 0 /First 0 /Length 0 >>\nstream\n\nendstream\nendobj\n"

        assertThat(sound(stream, at = HEADER.length)).isTrue()
        assertThat(sound(other, at = HEADER.length)).isFalse()
    }

    @Test
    fun `follows the XRefStm of a hybrid file`() {
        val stream = "6 0 obj\n<< /Type /XRef /Size 7 /W [1 2 1] /Length 0 >>\nstream\n\nendstream\nendobj\n"
        val body = HEADER + stream
        val good = body + table(extra = " /XRefStm ${HEADER.length}")
        val wrong = body + table(extra = " /XRefStm ${HEADER.length + 4}")

        assertThat(sound(good, at = body.length)).isTrue()
        assertThat(sound(wrong, at = body.length)).isFalse()
    }

    @Test
    fun `reads only the first level of the trailer`() {
        // Un /Prev faux caché dans une chaîne et dans un dictionnaire imbriqué : ni l'un ni l'autre n'est le /Prev.
        val nested = " /Info << /Title (a >> /Prev 3) /Sub << /Prev 99 >> >> /ID [<00ff> <00ff>] % /Prev 5" + "\n"

        assertThat(sound(HEADER + table(extra = nested), at = HEADER.length)).isTrue()
    }

    @Test
    fun `refuses a table that is not followed by its trailer`() {
        val broken = HEADER + "xref\n0 2\n0000000000 65535 f \n%% déchet\ntrailer\n<< /Size 2 >>\n"

        assertThat(sound(broken, at = HEADER.length)).isFalse()
    }

    @Test
    fun `finds the name Encrypt whole, followed by a blank, a delimiter or the end`() {
        for (text in listOf("<< /Encrypt 5 0 R >>", "<</Encrypt<</Filter/Standard>>>>", "x /Encrypt")) {
            assertThat(namesEncryption(text.toByteArray(Charsets.ISO_8859_1))).isTrue()
        }
        for (text in listOf("<< /Encrypted true >>", "<< /EncryptMetadata false >>", "Encrypt 5 0 R", "")) {
            assertThat(namesEncryption(text.toByteArray(Charsets.ISO_8859_1))).isFalse()
        }
    }

    @Test
    fun `finds the name across the reading windows, and only whole there too`() {
        for ((start, after, found) in listOf(
            Triple(WINDOW - 4, ' ', true), // coupé par la fin de la fenêtre
            Triple(WINDOW - NAME.length, ' ', true), // entier dans la fenêtre, l'octet qui le termine dans la suivante
            Triple(WINDOW - NAME.length, 'e', false), // idem, mais `/Encrypte` : la fin de la fenêtre ne termine rien
        )) {
            val bytes = ByteArray(2 * WINDOW) { 'x'.code.toByte() }
            (NAME + after).toByteArray(Charsets.ISO_8859_1).copyInto(bytes, start)

            assertThat(namesEncryption(bytes)).isEqualTo(found)
        }
    }

    private fun namesEncryption(bytes: ByteArray): Boolean = StructureCheck.namesEncryption(ArrayBytes(bytes))

    private fun sound(body: String, at: Int): Boolean = isSound(bytes(body, at))

    private fun isSound(bytes: ByteArray): Boolean = StructureCheck.isSound(ArrayBytes(bytes))

    private fun bytes(body: String, at: Int): ByteArray =
        (body + "startxref\n$at\n%%EOF\n").toByteArray(Charsets.ISO_8859_1)

    /** Des octets en mémoire : le fichier de chaque essai. */
    private class ArrayBytes(private val bytes: ByteArray) : ByteSource {
        override val length: Long get() = bytes.size.toLong()

        override fun read(offset: Long, size: Int): ByteArray =
            bytes.copyOfRange(offset.toInt(), offset.toInt() + size)
    }

    private companion object {
        const val HEADER = "%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n"
        const val OBJECT_2 = "2 0 obj\n<< /Author (b) >>\nendobj\n"

        /** Ce que lit d'un coup `namesEncryption` (`WINDOW_BYTES`, privé à son fichier). */
        const val WINDOW = 64 * 1024
        const val NAME = "/Encrypt"

        fun table(prev: Long? = null, extra: String = ""): String =
            "xref\n0 2\n0000000000 65535 f \n0000000009 00000 n \ntrailer\n<< /Size 2 /Root 1 0 R" +
                (prev?.let { " /Prev $it" } ?: "") + extra + " >>\n"
    }
}
