package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream

/**
 * La lecture d'une définition d'objet sans PdfBox (D-062, B.5, point 3) : un dictionnaire en jetons, écrit dans le
 * fichier ou membre d'un flux d'objets, écrits à la main.
 */
class ObjectDefinitionsTest {

    @Test
    fun `tokens keep references, strings and reals, and ignore blanks and comments`() {
        val page = tokens(PAGE)!!
        val respaced = tokens(
            "<</MediaBox[ 0 0 612 792 ]/Contents 5  0 R % un commentaire\n" +
                "/Rotate 90/T(a b)/H<00ff>/R 1.5/D<</K true>>>>",
        )

        assertThat(page["Contents"]).containsExactly("5", "0", "R").inOrder()
        assertThat(page["MediaBox"]).containsExactly("[", "0", "0", "612", "792", "]").inOrder()
        assertThat(page["T"]).containsExactly("(a b)")
        assertThat(page["D"]).containsExactly("<<", "/K", "true", ">>").inOrder()
        assertThat(respaced).isEqualTo(page)
        assertThat(tokens(PAGE.replace("5 0 R", "7 0 R"))).isNotEqualTo(page)
        assertThat(tokens(PAGE.replace("(a b)", "(a c)"))).isNotEqualTo(page)
        assertThat(tokens(PAGE.replace("1.5", "1.6"))).isNotEqualTo(page)
    }

    @Test
    fun `tokens refuse a malformed dictionary`() {
        assertThat(tokens("<< /A [1 2 >>")).isNull()
        assertThat(tokens("<< /A (open >>")).isNull()
        assertThat(tokens("<< 12 /A >>")).isNull()
        assertThat(tokens("[1 2]")).isNull()
    }

    @Test
    fun `reads a filed object, and calls unreadable what is not a dictionary there`() {
        val file = "%PDF-1.7\n4 0 obj\n$PAGE\nendobj\n5 0 obj\n[1 2]\nendobj\n"
        val page = file.indexOf("4 0 obj").toLong()

        assertThat((ObjectDefinitions.filed(bytes(file), page) as Definition.Dictionary).entries).isEqualTo(tokens(PAGE))
        assertThat(ObjectDefinitions.filed(bytes(file), file.indexOf("5 0 obj").toLong()))
            .isEqualTo(Definition.Unreadable)
        assertThat(ObjectDefinitions.filed(bytes(file), page + 2)).isEqualTo(Definition.Unreadable)
    }

    @Test
    fun `reads a member of an object stream, compressed or not`() {
        for (compressed in listOf(true, false)) {
            val (file, stream) = objectStream(compressed)
            val page = ObjectDefinitions.stored(bytes(file), stream, number = 4, DecodingBudget(Long.MAX_VALUE))
            val catalog = ObjectDefinitions.stored(bytes(file), stream, number = 3, DecodingBudget(Long.MAX_VALUE))

            assertThat((page as Definition.Dictionary).entries).isEqualTo(tokens(PAGE))
            assertThat((catalog as Definition.Dictionary).entries).isEqualTo(tokens(CATALOG))
        }
    }

    @Test
    fun `a missing member, a stream that is not an object stream, or a filter it does not follow, is unreadable`() {
        val (file, stream) = objectStream(compressed = true)
        val budget = DecodingBudget(Long.MAX_VALUE)

        assertThat(ObjectDefinitions.stored(bytes(file), stream, number = 9, budget)).isEqualTo(Definition.Unreadable)
        assertThat(ObjectDefinitions.stored(bytes(file.replace("/ObjStm", "/XObjX")), stream, 4, budget))
            .isEqualTo(Definition.Unreadable)
        assertThat(ObjectDefinitions.stored(bytes(file.replace("/FlateDecode", "/LZWDecode")), stream, 4, budget))
            .isEqualTo(Definition.Unreadable)
    }

    @Test
    fun `an object stream that decodes beyond the budget is too costly`() {
        val (file, stream) = objectStream(compressed = true)
        val decoded = members().length.toLong()

        assertThat(ObjectDefinitions.stored(bytes(file), stream, 4, DecodingBudget(decoded - 1)))
            .isEqualTo(Definition.TooCostly)
        assertThat(ObjectDefinitions.stored(bytes(file), stream, 4, DecodingBudget(decoded)))
            .isInstanceOf(Definition.Dictionary::class.java)
    }

    /**
     * Un flux d'objets se décode dans le tas : au-delà de sa borne, il coûte trop, même sous un budget sans fin. Des
     * blancs après le dernier membre, que le Flate réduit à presque rien : un flux piégé de la même façon.
     */
    @Test
    fun `an object stream that decodes beyond what the heap holds is too costly`() {
        val held = ObjectDefinitions.STREAM_HEAP_BYTES - members().length
        val budget = DecodingBudget(Long.MAX_VALUE)
        val (fits, fitsAt) = objectStream(compressed = true, blanks = held)
        val (over, overAt) = objectStream(compressed = true, blanks = held + 1)

        assertThat(ObjectDefinitions.stored(bytes(fits), fitsAt, 4, budget)).isInstanceOf(Definition.Dictionary::class.java)
        assertThat(ObjectDefinitions.stored(bytes(over), overAt, 4, budget)).isEqualTo(Definition.TooCostly)
    }

    private companion object {
        const val PAGE = "<< /MediaBox [0 0 612 792] /Contents 5 0 R /Rotate 90 /T (a b) /H <00ff> /R 1.5 " +
            "/D << /K true >> >>"
        const val CATALOG = "<< /Type /Catalog /Pages 2 0 R >>"

        fun bytes(text: String) = ArrayBytes(text.toByteArray(Charsets.ISO_8859_1))

        fun tokens(dictionary: String): Map<String, List<String>>? =
            PdfScanner(bytes(dictionary), 0).dictionaryTokens()

        /** L'en-tête et les membres d'un flux d'objets : 3, le catalogue, puis 4, la page. */
        fun members(): String {
            val first = "$CATALOG\n"
            val header = "3 0 4 ${first.length} "
            return header + first + PAGE
        }

        /** Un fichier qui porte le flux d'objets 10, ses membres suivis de [blanks] espaces ; sa position. */
        fun objectStream(compressed: Boolean, blanks: Int = 0): Pair<String, Long> {
            val members = members() + " ".repeat(blanks)
            val first = members.indexOf("<<")
            val data = if (compressed) deflated(members) else members
            val filter = if (compressed) "/Filter /FlateDecode " else ""
            val prefix = "%PDF-1.7\n"
            val stream = "10 0 obj\n<< /Type /ObjStm /N 2 /First $first $filter/Length ${data.length} >>\nstream\n" +
                data + "\nendstream\nendobj\n"
            return prefix + stream to prefix.length.toLong()
        }

        fun deflated(text: String): String {
            val out = ByteArrayOutputStream()
            DeflaterOutputStream(out).use { it.write(text.toByteArray(Charsets.ISO_8859_1)) }
            return String(out.toByteArray(), Charsets.ISO_8859_1)
        }
    }
}
