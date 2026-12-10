package com.pdftech.pdf_tech.engine.document

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.DeflaterOutputStream

/**
 * Un PDF écrit octet par octet, sans PdfBox, pour les tests JVM et instrumentés (`src/sharedTest`). Les objets sont
 * numérotés par l'appelant, l'objet 1 est le catalogue. Ils sont écrits en clair ou dans des flux d'objets compressés,
 * que PdfBox 2.0 n'écrit pas. La table des références est un flux ; sans elle, PdfBox reconstruit le trailer en
 * cherchant les objets dans le fichier (`trailerWasRebuild`).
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
        repeat(flatePasses) { encoded = deflate(encoded) }
        val filters = List(flatePasses) { "/FlateDecode" }.joinToString(" ", "[", "]")
        val dictionary = "<< /Type /ObjStm /N ${objects.size} /First ${header.length} /Filter $filters " +
            "/Length ${encoded.size} >>"
        plain[number] = stream(dictionary, encoded)
    }

    /** Écrit le fichier dans [file] : les objets en clair, puis, si [table], la table des références en flux. */
    fun write(file: File, table: Boolean = true): File {
        val pdf = ByteArrayOutputStream()
        pdf.write(ascii("%PDF-1.7\n"))
        val offsets = plain.mapValues { (number, body) -> pdf.size().also { pdf.write(indirect(number, body)) } }
        if (table) {
            val tableNumber = maxOf(offsets.keys.max(), members.keys.maxOrNull() ?: 0) + 1
            val tableOffset = pdf.size()
            val rows = ByteArrayOutputStream()
            for (number in 0 until tableNumber) {
                val member = members[number]
                when {
                    number in offsets -> rows.row(type = 1, field = offsets.getValue(number).toLong(), second = 0)
                    member != null -> rows.row(type = 2, field = member.first.toLong(), second = member.second)
                    else -> rows.row(type = 0, field = 0, second = FREE_GENERATION)
                }
            }
            rows.row(type = 1, field = tableOffset.toLong(), second = 0)
            val entries = rows.toByteArray()
            val dictionary = "<< /Type /XRef /Size ${tableNumber + 1} /W [1 4 2] /Root 1 0 R /Length ${entries.size} >>"
            pdf.write(indirect(tableNumber, stream(dictionary, entries)))
            pdf.write(ascii("startxref\n$tableOffset\n"))
        }
        pdf.write(ascii("%%EOF\n"))
        file.writeBytes(pdf.toByteArray())
        return file
    }

    private fun stream(dictionary: String, content: ByteArray) =
        ascii("$dictionary\nstream\n") + content + ascii("\nendstream")

    private fun indirect(number: Int, body: ByteArray) = ascii("$number 0 obj\n") + body + ascii("\nendobj\n")

    private fun deflate(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(bytes) } }.toByteArray()

    /** Une entrée de la table en flux, `/W [1 4 2]`, en gros-boutiste. */
    private fun ByteArrayOutputStream.row(type: Int, field: Long, second: Int) {
        write(type)
        for (shift in intArrayOf(24, 16, 8, 0)) write((field shr shift).toInt() and BYTE)
        write(second shr 8 and BYTE)
        write(second and BYTE)
    }

    private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII)

    private companion object {
        const val FREE_GENERATION = 0xFFFF
        const val BYTE = 0xFF
    }
}
