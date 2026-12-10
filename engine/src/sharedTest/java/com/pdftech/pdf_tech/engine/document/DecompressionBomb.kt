package com.pdftech.pdf_tech.engine.document

/**
 * Une bombe de décompression (D-060, décision 4) : un catalogue, et ses pages dans un flux d'objets compressé, l'objet
 * des pages suivi de [unrolledBytes] espaces, que PdfBox décode à l'ouverture. Le fichier pèse une infime part de ce
 * qu'il déroule.
 */
internal fun decompressionBomb(unrolledBytes: Int): HandWrittenPdf = HandWrittenPdf()
    .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
    .putStream(
        4,
        mapOf(
            2 to "<< /Type /Pages /Kids [3 0 R] /Count 1 >>" + " ".repeat(unrolledBytes),
            3 to "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>",
        ),
    )
