package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName

/**
 * La rotation d'une page telle que PdfRenderer l'affiche (D-060, décision 6) : `CPDF_Page::GetPageRotation` et
 * `CPDF_Page::GetPageAttr` de PDFium, lus dans ses sources. PdfBox et pdf.js comptent 0 pour un `/Rotate` qui n'est pas
 * un multiple de 90 (`PDPage.getRotation`) : une page en `/Rotate 100`, que PdfRenderer affiche à 90°, resterait à 90°
 * après un quart de tour.
 *
 * - **La valeur** : le premier `/Rotate` en remontant `/Parent` depuis la page, quel que soit son type ([PageAttributes]). Un
 *   objet déclaré `null` arrête la remontée, à 0.
 * - **Le nombre** : un entier se prend tel quel, un réel tronqué vers zéro, saturés aux bornes d'un `Int` (au-delà,
 *   PDFium reboucle ou rend 0 selon sa version : le cas n'est pas spécifié). Ce qui n'est pas un nombre vaut 0.
 * - **Les quarts de tour** : le nombre divisé par 90 vers zéro, réduit modulo 4, ramené dans [0, 4).
 */
internal class DisplayedRotation(document: COSDocument) {
    private val attributes = PageAttributes(document)

    /** La rotation que PdfRenderer affiche pour [page] : 0, 90, 180 ou 270 degrés. */
    fun of(page: COSDictionary): Int {
        val quarters = degrees(attributes.find(page, COSName.ROTATE)) / QUARTER_TURN % QUARTERS
        return (if (quarters < 0) quarters + QUARTERS else quarters) * QUARTER_TURN
    }

    private fun degrees(value: COSBase?): Int = when (value) {
        is COSInteger -> value.longValue().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
        // Vers zéro, saturé aux bornes d'un Int.
        is COSFloat -> value.floatValue().toInt()
        else -> 0
    }

    private companion object {
        const val QUARTER_TURN = 90
        const val QUARTERS = 4
    }
}
