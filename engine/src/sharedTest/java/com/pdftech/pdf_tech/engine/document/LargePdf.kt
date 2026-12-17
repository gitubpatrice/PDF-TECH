package com.pdftech.pdf_tech.engine.document

/**
 * Un PDF sain d'environ [bytes] octets : le catalogue, ses pages, une page, et un flux de [bytes] octets nuls, sans
 * filtre, que le catalogue désigne et qui fait le poids ; quatre objets, hors la table des références. PdfBox charge à
 * l'ouverture tout ce que le catalogue atteint : il recopie ce flux dans sa mémoire de travail.
 */
internal fun largePdf(bytes: Int): HandWrittenPdf = HandWrittenPdf()
    .put(1, "<< /Type /Catalog /Pages 2 0 R /Lest 4 0 R >>")
    .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
    .put(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>")
    .putPadding(4, bytes)
