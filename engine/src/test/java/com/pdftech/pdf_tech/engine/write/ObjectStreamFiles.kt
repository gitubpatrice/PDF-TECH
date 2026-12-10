package com.pdftech.pdf_tech.engine.write

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.DeflaterOutputStream

/**
 * Des PDF 1.5 dont les objets tiennent dans un flux d'objets compressé, écrits à la main : PdfBox 2.0 n'en écrit pas,
 * et sa réécriture complète les remet en clair, hors flux, ce que compte [SavePlan.outputBytes]. Une page, et des
 * objets que le catalogue désigne (`/Membres`), donc que PdfBox analyse à l'ouverture ; la table des références est un
 * flux sans filtre.
 */
internal object ObjectStreamFiles {
    /**
     * Écrit dans [file] un PDF dont le flux d'objets porte [members], un objet chacun. Si [decodes] est faux, le flux a
     * sa taille mais ne se décode pas (un filtre inconnu) : le catalogue désigne alors le flux lui-même,
     * que PdfBox lit sans le décoder ; ses membres, illisibles, feraient refuser le document à l'ouverture.
     */
    fun write(file: File, members: List<String>, decodes: Boolean = true): File {
        val references =
            if (decodes) members.indices.joinToString(" ") { "${FIRST_MEMBER + it} 0 R" } else "$STREAM_NUMBER 0 R"
        val objects = listOf(
            ascii("<< /Type /Catalog /Pages 2 0 R /Membres [$references] >>"),
            ascii("<< /Type /Pages /Kids [3 0 R] /Count 1 >>"),
            ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>"),
            objectStream(members, decodes),
        )
        val pdf = ByteArrayOutputStream()
        pdf.write(ascii("%PDF-1.7\n"))
        val offsets = objects.mapIndexed { index, body -> pdf.size().also { pdf.write(indirect(index + 1, body)) } }

        val table = FIRST_MEMBER + members.size
        val tableOffset = pdf.size()
        val rows = ByteArrayOutputStream()
        rows.row(type = 0, field = 0, generation = FREE_GENERATION)
        offsets.forEach { rows.row(type = 1, field = it.toLong(), generation = 0) }
        members.indices.forEach { rows.row(type = 2, field = STREAM_NUMBER.toLong(), generation = it) }
        rows.row(type = 1, field = tableOffset.toLong(), generation = 0)
        val entries = rows.toByteArray()
        val dictionary = "<< /Type /XRef /Size ${table + 1} /W [1 4 2] /Root 1 0 R /Length ${entries.size} >>"
        pdf.write(indirect(table, stream(dictionary, entries)))
        pdf.write(ascii("startxref\n$tableOffset\n%%EOF\n"))

        file.writeBytes(pdf.toByteArray())
        return file
    }

    /** Le flux d'objets : la liste « numéro position », puis les objets, un par ligne ; compressé. */
    private fun objectStream(members: List<String>, decodes: Boolean): ByteArray {
        val header = StringBuilder()
        val body = StringBuilder()
        members.forEachIndexed { index, member ->
            header.append("${FIRST_MEMBER + index} ${body.length} ")
            body.append(member).append('\n')
        }
        val encoded = deflate(ascii("$header$body"))
        val filter = if (decodes) "FlateDecode" else UNKNOWN_FILTER
        val dictionary =
            "<< /Type /ObjStm /N ${members.size} /First ${header.length} /Filter /$filter /Length ${encoded.size} >>"
        return stream(dictionary, encoded)
    }

    private fun stream(dictionary: String, content: ByteArray) =
        ascii("$dictionary\nstream\n") + content + ascii("\nendstream")

    private fun indirect(number: Int, body: ByteArray) = ascii("$number 0 obj\n") + body + ascii("\nendobj\n")

    private fun deflate(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(bytes) } }.toByteArray()

    /** Une entrée de la table en flux, `/W [1 4 2]`, en gros-boutiste. */
    private fun ByteArrayOutputStream.row(type: Int, field: Long, generation: Int) {
        write(type)
        for (shift in intArrayOf(24, 16, 8, 0)) write((field shr shift).toInt() and BYTE)
        write(generation shr 8 and BYTE)
        write(generation and BYTE)
    }

    private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII)

    /** Le flux d'objets est l'objet 4 ; ses membres suivent. */
    private const val STREAM_NUMBER = 4
    private const val FIRST_MEMBER = 5
    private const val FREE_GENERATION = 0xFFFF
    private const val BYTE = 0xFF

    /**
     * Un filtre que PdfBox ne connaît pas : le flux ne se décode pas, par une `IOException`. Un Deflate abîmé ferait de
     * même sous Android, mais PdfBox-Android le journalise d'abord par `android.util.Log`, absent de la JVM.
     */
    private const val UNKNOWN_FILTER = "PdfTechInconnu"
}
