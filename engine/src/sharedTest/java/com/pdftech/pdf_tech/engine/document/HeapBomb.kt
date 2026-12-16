package com.pdftech.pdf_tech.engine.document

/**
 * Une bombe du tas (D-060, F2 ; D-061, E1, point 5) : le catalogue désigne un tableau de [mebibytes] Mio de tableaux
 * vides, rangé dans un flux d'objets compressé, d'environ 1 Kio par Mio. PdfBox charge à l'ouverture tout ce que le
 * catalogue atteint, et fait de chaque `[]` un `COSArray` : environ 15 octets de tas par octet analysé (mesuré sur
 * l'API 34, D-060). Rien ne l'arrête avant : le compte d'objets n'y en voit qu'un, et le flux décodé tient sous le
 * plafond de la mémoire de travail, relatif à la taille du fichier, que grossit un flux de [paddingMebibytes] Mio
 * d'octets nuls, sans filtre, que le catalogue désigne aussi (D-061, E3.5).
 *
 * Elle s'écrit ici plutôt que dans `corpus/limites/` : qpdf en ferait environ 63 octets de mémoire par octet analysé
 * (mesuré : 8 Mio de `[]` lus en 507 Mio), soit près de 4 Gio pour la garde des polices de la CI, qui relit tous les
 * objets du corpus. Le flux de la bombe n'est jamais tenu entier en mémoire, ni ici ni ailleurs.
 */
internal fun heapBomb(mebibytes: Int, paddingMebibytes: Int): HandWrittenPdf = HandWrittenPdf()
    .put(1, "<< /Type /Catalog /Pages 2 0 R /Bombe 5 0 R /Bourrage 6 0 R >>")
    .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
    .put(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>")
    .putStream(4, member = 5) { out ->
        val mebibyte = EMPTY_ARRAY.repeat(MIB / EMPTY_ARRAY.length).toByteArray(Charsets.US_ASCII)
        out.write('['.code)
        repeat(mebibytes) { out.write(mebibyte) }
        out.write(']'.code)
    }
    .putPadding(6, paddingMebibytes * MIB)

private const val EMPTY_ARRAY = "[]"
private const val MIB = 1024 * 1024
