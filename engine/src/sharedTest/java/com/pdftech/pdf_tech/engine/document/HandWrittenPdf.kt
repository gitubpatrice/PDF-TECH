package com.pdftech.pdf_tech.engine.document

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

/**
 * Un PDF écrit octet par octet, sans PdfBox, pour les tests JVM et instrumentés (`src/sharedTest`). Les objets sont
 * numérotés par l'appelant, l'objet 1 est le catalogue. Ils sont écrits en clair ou dans des flux d'objets compressés,
 * que PdfBox 2.0 n'écrit pas. La table des références ([Table]) est un flux par défaut ; sans table, PdfBox reconstruit
 * le trailer en cherchant les objets dans le fichier (`trailerWasRebuild`).
 */
internal class HandWrittenPdf {
    private val plain = sortedMapOf<Int, ByteArray>()

    /** Les membres des flux d'objets : leur numéro, et leur flux et leur rang dans ce flux. */
    private val members = mutableMapOf<Int, Pair<Int, Int>>()

    /** L'objet [number], de corps [body] (vide : `N 0 obj endobj`). */
    fun put(number: Int, body: String): HandWrittenPdf = apply { plain[number] = ascii(body) }

    /**
     * Le flux d'objets [number], qui porte [objects] (numéro et corps de chacun). `/FlateDecode` y est appliqué
     * [flatePasses] fois, et nommé autant de fois dans `/Filter`.
     */
    fun putStream(number: Int, objects: Map<Int, String>, flatePasses: Int = 1): HandWrittenPdf = apply {
        val header = StringBuilder()
        val body = StringBuilder()
        objects.entries.forEachIndexed { index, (member, text) ->
            header.append("$member ${body.length} ")
            body.append(text).append('\n')
            members[member] = number to index
        }
        var encoded = ascii("$header$body")
        repeat(flatePasses) { encoded = deflated(encoded) }
        putObjectStream(number, objects.size, header.length, flatePasses, encoded)
    }

    /**
     * Le flux d'objets [number], qui ne porte que l'objet [member], dont [body] écrit le corps : il est compressé au fil
     * de l'écriture, sans être jamais tenu entier en mémoire ([heapBomb]).
     */
    fun putStream(number: Int, member: Int, body: (OutputStream) -> Unit): HandWrittenPdf = apply {
        val header = "$member 0 "
        members[member] = number to 0
        val encoded = deflated { out ->
            out.write(ascii(header))
            body(out)
        }
        putObjectStream(number, count = 1, header.length, flatePasses = 1, encoded)
    }

    /** Le flux [number] de [length] octets nuls, sans filtre : il grossit le fichier ([heapBomb]). */
    fun putPadding(number: Int, length: Int): HandWrittenPdf = apply {
        plain[number] = stream("<< /Length $length >>", ByteArray(length))
    }

    /** Le flux d'objets [number] : [count] objets, le premier à [first], et [encoded] compressé [flatePasses] fois. */
    private fun putObjectStream(number: Int, count: Int, first: Int, flatePasses: Int, encoded: ByteArray) {
        val filters = List(flatePasses) { "/FlateDecode" }.joinToString(" ", "[", "]")
        val dictionary = "<< /Type /ObjStm /N $count /First $first /Filter $filters /Length ${encoded.size} >>"
        plain[number] = stream(dictionary, encoded)
    }

    /**
     * Écrit le fichier dans [file] : les objets en clair, puis la [table] des références. [trailer] s'ajoute au
     * dictionnaire de chaque table : un `/ID`, par exemple.
     */
    fun write(file: File, table: Table = Table.STREAM, trailer: String = ""): File {
        val pdf = ByteArrayOutputStream()
        pdf.write(ascii("%PDF-1.7\n"))
        val offsets = plain.mapValues { (number, body) -> pdf.size().also { pdf.write(indirect(number, body)) } }
            .toMutableMap()
        // La table en flux prend le numéro qui suit tous les autres ; une table classique seule ne déclare qu'eux.
        val streamNumber = maxOf(offsets.keys.max(), members.keys.maxOrNull() ?: 0) + 1
        val streamOffset = pdf.size()
        if (table.stream) {
            offsets[streamNumber] = streamOffset
            pdf.write(xrefStream(streamNumber, offsets, trailer))
        }
        val size = if (table.stream) streamNumber + 1 else streamNumber
        val start = when {
            table.classic -> pdf.size().also { pdf.write(classicTable(size, offsets, trailer)) }
            table.stream -> streamOffset
            else -> null
        }
        pdf.endSection(start)
        if (table == Table.HYBRID) {
            val second = pdf.size()
            pdf.write(ascii("xref\n0 0\ntrailer\n<< /Size $size /Root 1 0 R /Prev $start /XRefStm $streamOffset $trailer >>\n"))
            pdf.endSection(second)
        }
        file.writeBytes(pdf.toByteArray())
        return file
    }

    /**
     * La table des références d'un fichier : aucune, en flux, classique, ou les deux (fichier hybride, ISO 32000-1,
     * §7.5.8.4), écrit comme Word 365 : une table classique, qui déclare les objets en clair et dit libres les membres
     * des flux d'objets, puis une seconde section, vide, dont le trailer désigne par `/XRefStm` la table en flux, qui
     * les déclare tous. D'une seule section, les membres dits libres ou absents de sa table, le PDFium d'Android 16 et
     * pypdfium2 n'ouvraient pas une page compressée, et qpdf lisait supprimés les membres dits libres (D-061, E4).
     */
    enum class Table(val stream: Boolean, val classic: Boolean) {
        NONE(stream = false, classic = false),
        STREAM(stream = true, classic = false),
        CLASSIC(stream = false, classic = true),
        HYBRID(stream = true, classic = true),
    }

    /** L'objet [number], table en flux : chaque objet jusqu'à elle, elle comprise, d'après [offsets]. */
    private fun xrefStream(number: Int, offsets: Map<Int, Int>, trailer: String): ByteArray {
        val rows = ByteArrayOutputStream()
        for (each in 0..number) {
            val offset = offsets[each]
            val member = members[each]
            when {
                offset != null -> rows.row(type = 1, field = offset.toLong(), second = 0)
                member != null -> rows.row(type = 2, field = member.first.toLong(), second = member.second)
                else -> rows.row(type = 0, field = 0, second = FREE_GENERATION)
            }
        }
        val entries = rows.toByteArray()
        val dictionary = "<< /Type /XRef /Size ${number + 1} /W [1 4 2] /Root 1 0 R $trailer /Length ${entries.size} >>"
        return indirect(number, stream(dictionary, entries))
    }

    /** La table classique des objets 0 à [size] exclu, puis son trailer, qui porte [trailer]. */
    private fun classicTable(size: Int, offsets: Map<Int, Int>, trailer: String): ByteArray {
        val table = StringBuilder("xref\n0 $size\n")
        for (number in 0 until size) {
            val offset = offsets[number]
            table.append(if (offset == null) "0000000000 65535 f\r\n" else "%010d 00000 n\r\n".format(offset))
        }
        table.append("trailer\n<< /Size $size /Root 1 0 R $trailer >>\n")
        return ascii(table.toString())
    }

    /** Une entrée de la table en flux, `/W [1 4 2]`, en gros-boutiste. */
    private fun ByteArrayOutputStream.row(type: Int, field: Long, second: Int) {
        write(type)
        for (shift in intArrayOf(24, 16, 8, 0)) write((field shr shift).toInt() and BYTE)
        write(second shr 8 and BYTE)
        write(second and BYTE)
    }

    companion object {
        private const val FREE_GENERATION = 0xFFFF
        private const val BYTE = 0xFF
        private val STARTXREF = Regex("""startxref\s+(\d+)""")
        private val SIZE = Regex("""/Size\s+(\d+)""")

        /**
         * [file] complété sous [output] d'un ajout en table classique, comme l'écrit un enregistrement incrémental : les
         * objets de [objects] (numéro et corps) redéfinis en clair, le trailer de l'ajout désignant par `/Prev` la
         * dernière section de [file]. Après un fichier hybride dont ils sont membres d'un flux d'objets, c'est la
         * révision que le PdfRenderer d'Android 11 à 15 ne voit pas (D-061, E4).
         */
        fun updated(file: File, objects: Map<Int, String>, output: File): File {
            val pdf = ByteArrayOutputStream()
            val original = file.readBytes()
            pdf.write(original)
            val text = String(original, Charsets.ISO_8859_1)
            val previous = STARTXREF.findAll(text).last().groupValues[1]
            val size = maxOf(SIZE.findAll(text).last().groupValues[1].toInt(), objects.keys.max() + 1)
            val offsets = objects.toSortedMap().mapValues { (number, body) ->
                pdf.size().also { pdf.write(indirect(number, ascii(body))) }
            }
            val start = pdf.size()
            val table = StringBuilder("xref\n")
            offsets.forEach { (number, offset) -> table.append("$number 1\n%010d 00000 n\r\n".format(offset)) }
            pdf.write(ascii("${table}trailer\n<< /Size $size /Root 1 0 R /Prev $previous >>\n"))
            pdf.endSection(start)
            output.writeBytes(pdf.toByteArray())
            return output
        }

        private fun stream(dictionary: String, content: ByteArray) =
            ascii("$dictionary\nstream\n") + content + ascii("\nendstream")

        private fun indirect(number: Int, body: ByteArray) = ascii("$number 0 obj\n") + body + ascii("\nendobj\n")

        private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII)

        /** La fin d'une section : la position de sa table, [start] (aucune : pas de `startxref`), puis `%%EOF`. */
        private fun ByteArrayOutputStream.endSection(start: Int?) {
            start?.let { write(ascii("startxref\n$it\n")) }
            write(ascii("%%EOF\n"))
        }
    }
}
