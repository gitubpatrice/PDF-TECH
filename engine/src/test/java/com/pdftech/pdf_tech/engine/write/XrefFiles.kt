package com.pdftech.pdf_tech.engine.write

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File
import java.util.zip.InflaterInputStream

/**
 * Des PDF de quelques pages écrits par PdfBox, à table classique ou en flux, et la lecture de leur dernière section de
 * références dans les octets, sans PdfBox.
 */
internal object XrefFiles {

    /** Un PDF de [count] pages, écrit dans [file] ; la première page n'est pas l'objet le plus haut. */
    fun pages(file: File, count: Int, streamTable: Boolean): File {
        PDDocument().use { document ->
            repeat(count) { document.addPage(PDPage()) }
            document.document.setIsXRefStream(streamTable)
            document.save(file)
        }
        return file
    }

    fun startxref(pdf: ByteArray): Int = STARTXREF.findAll(text(pdf)).last().groupValues[1].toInt()

    /** Le texte de la dernière section : la table classique et son trailer, ou l'objet de la table en flux. */
    fun lastSection(pdf: ByteArray): String = text(pdf).substring(startxref(pdf)).substringBefore("startxref")

    fun lastSize(pdf: ByteArray): Int = SIZE.findAll(text(pdf)).last().groupValues[1].toInt()

    fun highestObject(pdf: ByteArray): Int = OBJECT.findAll(text(pdf)).maxOf { it.groupValues[1].toInt() }

    /** Le numéro de l'objet écrit à la position [offset]. */
    fun objectAt(pdf: ByteArray, offset: Int): Int =
        checkNotNull(OBJECT_HEAD.matchAt(text(pdf), offset)) { "aucun objet à $offset" }.groupValues[1].toInt()

    /** Les entrées en usage (type 1) de la dernière section, une table en flux : numéro d'objet → position. */
    fun streamEntries(pdf: ByteArray): Map<Int, Long> {
        val start = startxref(pdf)
        val head = text(pdf).substring(start).substringBefore("stream")
        val widths = numbers(checkNotNull(W.find(head)) { "pas de /W" }.groupValues[1])
        val index = numbers(checkNotNull(INDEX.find(head)) { "pas de /Index" }.groupValues[1])
        var data = start + head.length + "stream".length
        while (pdf[data] == '\r'.code.toByte() || pdf[data] == '\n'.code.toByte()) data++
        val rows = InflaterInputStream(pdf.inputStream(data, pdf.size - data)).readBytes()
        val bounds = widths.runningFold(0) { at, width -> at + width.toInt() } // début de chaque champ d'une ligne
        fun field(row: Int, k: Int): Long =
            (bounds[k] until bounds[k + 1]).fold(0L) { value, at -> value * 256 + (rows[row + at].toInt() and 0xFF) }

        val entries = mutableMapOf<Int, Long>()
        var row = 0
        for ((first, count) in index.chunked(2)) {
            for (number in first until first + count) {
                val type = if (widths[0] == 0L) 1L else field(row, 0) // /W [0 …] : tout est de type 1
                if (type == 1L) entries[number.toInt()] = field(row, 1)
                row += bounds.last()
            }
        }
        return entries
    }

    private fun text(pdf: ByteArray): String = pdf.toString(Charsets.ISO_8859_1)

    private fun numbers(text: String): List<Long> = text.trim().split(Regex("""\s+""")).map(String::toLong)

    private val STARTXREF = Regex("""startxref\s+(\d+)""")
    private val SIZE = Regex("""/Size (\d+)""")
    private val OBJECT = Regex("""(?m)^(\d+) 0 obj""")
    private val OBJECT_HEAD = Regex("""(\d+) 0 obj""")
    private val W = Regex("""/W\s*\[([^\]]*)]""")
    private val INDEX = Regex("""/Index\s*\[([^\]]*)]""")
}
