package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream

/**
 * Les filtres d'un contenu, jugés avant que PdfBox les applique (D-062, D.4, point 6) : celui d'une page ou d'un formulaire,
 * dont on lit le texte, celui d'une annotation. Certains allouent d'après un nombre du fichier, sans le borner : le
 * prédicteur, deux lignes de sa largeur (D-060, F1) ; ceux des images, l'image entière. Un contenu de quelques octets
 * épuiserait ainsi le tas, ou, d'une largeur négative, ferait échouer la lecture.
 */
internal object ContentFilters {
    /** Les filtres qui rendent du texte, sous leurs deux noms ; un contenu n'en a pas d'autre. */
    private val TEXT = setOf(
        "FlateDecode", "Fl", "LZWDecode", "LZW", "ASCIIHexDecode", "AHx", "ASCII85Decode", "A85", "RunLengthDecode", "RL",
    )
    private val DP = COSName.getPDFName("DP")

    /** Les défauts de la norme, et le plus de composantes que lit PdfBox (`Predictor.wrapPredictor`). */
    private const val DEFAULT_BITS = 8
    private const val MAX_COLORS = 32

    /** Une ligne d'un mégaoctet : un contenu n'a pas de lignes, un prédicteur n'y a que quelques octets de large. */
    private const val MAX_ROW_BITS = 8L shl 20

    /** [content] se décode sans allouer plus que ce qu'il contient. */
    fun areBounded(content: COSStream): Boolean =
        each(content.getDictionaryObject(COSName.FILTER)).all { it is COSName && it.name in TEXT } &&
            each(content.getDictionaryObject(COSName.DECODE_PARMS, DP)).all { it !is COSDictionary || hasBoundedRows(it) }

    /** Les valeurs de [entry], une seule ou un tableau. */
    private fun each(entry: COSBase?): List<COSBase?> =
        if (entry is COSArray) List(entry.size(), entry::getObject) else listOfNotNull(entry)

    private fun hasBoundedRows(parameters: COSDictionary): Boolean {
        val columns = parameters.getInt(COSName.COLUMNS, 1)
        val colors = parameters.getInt(COSName.COLORS, 1).coerceAtMost(MAX_COLORS)
        val bits = parameters.getInt(COSName.BITS_PER_COMPONENT, DEFAULT_BITS)
        // Sans prédicteur, PdfBox ne lit pas ces nombres.
        return parameters.getInt(COSName.PREDICTOR) <= 1 ||
            minOf(columns, colors, bits) > 0 && columns.toLong() * colors * bits <= MAX_ROW_BITS
    }
}
