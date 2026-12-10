package com.pdftech.pdf_tech.engine.write

import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import java.io.File

/**
 * Des PDF 1.5 dont les objets tiennent dans un flux d'objets compressé ([HandWrittenPdf]) : PdfBox 2.0 n'en écrit pas,
 * et sa réécriture complète les remet en clair, hors flux, ce que borne [WrittenSize]. Une page, et des objets que le
 * catalogue désigne (`/Membres`), donc que PdfBox analyse à l'ouverture.
 */
internal object ObjectStreamFiles {
    /** Écrit dans [file] un PDF dont le flux d'objets porte [members], un objet chacun. */
    fun write(file: File, members: List<String>): File {
        val numbers = members.indices.map { FIRST_MEMBER + it }
        return HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R /Membres [${numbers.joinToString(" ") { "$it 0 R" }}] >>")
            .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
            .put(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>")
            .putStream(STREAM_NUMBER, numbers.zip(members).toMap())
            .write(file)
    }

    /** Le flux d'objets est l'objet 4 ; ses membres suivent. */
    private const val STREAM_NUMBER = 4
    const val FIRST_MEMBER = 5
}
