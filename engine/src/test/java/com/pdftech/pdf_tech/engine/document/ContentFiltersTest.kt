package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertWithMessage
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNull
import com.tom_roush.pdfbox.cos.COSStream
import org.junit.jupiter.api.Test

/** Les contenus que PdfBox peut décoder sans allouer d'après un nombre du fichier (D-062, D.4, point 6). */
class ContentFiltersTest {
    private val flate = name("FlateDecode")

    @Test
    fun `the filters of a text are bounded, those of an image are not`() {
        assertBounded(true, "aucun", filter = null)
        assertBounded(true, "un", flate)
        assertBounded(true, "deux, abrégés", array(name("AHx"), name("Fl")))
        listOf("DCTDecode", "CCITTFaxDecode", "JBIG2Decode", "JPXDecode", "Inconnu").forEach { filter ->
            assertBounded(false, filter, name(filter))
            assertBounded(false, "$filter, second", array(flate, name(filter)))
        }
        assertBounded(false, "pas un nom", COSDictionary())
    }

    @Test
    fun `the rows of a predictor are bounded`() {
        assertBounded(true, "ordinaire", flate, row(columns = 5))
        assertBounded(true, "au plafond", flate, row(columns = 1 shl 20))
        assertBounded(false, "au-delà", flate, row(columns = (1 shl 20) + 1))
        assertBounded(false, "au-delà, par ses composantes", flate, row(columns = 1 shl 16).with("Colors", 17))
        assertBounded(true, "composantes que PdfBox borne", flate, row(columns = 1).with("Colors", Int.MAX_VALUE))
        assertBounded(false, "au-delà d'un entier", flate, row(columns = Int.MAX_VALUE).with("Colors", 32))
        listOf("Columns", "Colors", "BitsPerComponent").forEach { key ->
            assertBounded(false, "$key négatif", flate, row(columns = 5).with(key, -100))
            assertBounded(false, "$key nul", flate, row(columns = 5).with(key, 0))
        }
        assertBounded(true, "sans prédicteur", flate, row(columns = Int.MAX_VALUE).with("Predictor", 1))
        assertBounded(false, "d'un tableau", array(flate), array(COSNull.NULL, row(columns = -1)))
    }

    /** PdfBox lit aussi `/DP`. */
    @Test
    fun `the short name of the parameters is read`() {
        val content = stream(flate).apply { setItem(name("DP"), row(columns = -1)) }

        assertWithMessage("DP").that(ContentFilters.areBounded(content)).isFalse()
    }

    private fun assertBounded(expected: Boolean, case: String, filter: COSBase?, parameters: COSBase? = null) {
        val content = stream(filter).apply { setItem(COSName.DECODE_PARMS, parameters) }
        assertWithMessage(case).that(ContentFilters.areBounded(content)).isEqualTo(expected)
    }

    private fun stream(filter: COSBase?) = COSStream().apply { setItem(COSName.FILTER, filter) }

    private fun array(vararg items: COSBase) = COSArray().apply { items.forEach(::add) }

    private fun row(columns: Int) = COSDictionary().with("Predictor", 12).with("Columns", columns)

    private fun COSDictionary.with(key: String, value: Int) = apply { setInt(key, value) }

    private fun name(name: String) = COSName.getPDFName(name)
}
