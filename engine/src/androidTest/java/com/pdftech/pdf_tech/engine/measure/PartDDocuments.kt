package com.pdftech.pdf_tech.engine.measure

import android.graphics.Bitmap
import com.pdftech.pdf_tech.engine.document.ContentPdf
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import kotlin.math.sqrt

/** Les documents des mesures de D (D-062, D.4.2), écrits sur l'appareil. */
internal object PartDDocuments {
    private const val LETTER = "/MediaBox [0 0 612 792]"
    private const val ANNOTATION = "/Type /Annot /F 4"
    private const val APPEARANCE = "/Type /XObject /Subtype /Form"
    private const val GROUP = "/Group << /S /Transparency >>"

    /** Une ligne de texte de page A4, en points. */
    private const val LINE = 400
    private const val LINE_HEIGHT = 12
    private const val LINES = 60

    /** Un mot, en points, et ce qu'une ligne en porte : une page en porte 840 sans que deux se couvrent. */
    private const val WORD = 40
    private const val WORDS_PER_LINE = 14

    /** L'interligne d'une page dense : ses cinq cents lignes y tiennent. */
    private const val ROW_STEP = 1.5

    /** Une page de [characters] caractères ordinaires, en lignes de cent, de deux polices, dans sa boîte ou sous elle. */
    fun densePage(characters: Int): HandWrittenPdf {
        val line = "Le texte dense d'une page ordinaire, sa ponctuation, ses mots courts ou longs, et ses 1234 nombres. ".take(100)
        val lines = (0 until characters / line.length).joinToString("\n") { row ->
            val font = if (row % 2 == 0) "H" else "T"
            "BT /$font 1 Tf 50 ${790 - row * ROW_STEP} Td ($line) Tj ET"
        }
        return ContentPdf.document(lines)
            .put(3, "<< /Font << /H 4 0 R /T 5 0 R >> >>")
            .put(5, "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman /Encoding /WinAnsiEncoding >>")
    }

    /** Une page de [characters] fois le même glyphe, à la même place : la recherche des doublons au pire. */
    fun stackedPage(characters: Int): HandWrittenPdf =
        ContentPdf.document("BT /H 12 Tf 0 Tw -6.672 Tc 50 700 Td\n" + "(${"a".repeat(100)}) Tj\n".repeat(characters / 100) + "ET")

    /**
     * [pages] pages de [annotations] annotations chacune, de cinq sortes en alternance : surlignage en « produit », tracé à
     * main levée, rectangle, texte avec sa police, tampon en image. Chacune a son apparence, comme les écrivent les lecteurs.
     */
    fun annotatedBook(pages: Int, annotations: Int): HandWrittenPdf {
        val pdf = HandWrittenPdf()
        val firstPage = 10
        val firstForm = firstPage + 2 * pages
        pdf.put(1, "<< /Type /Catalog /Pages 2 0 R >>")
        val kids = (0 until pages).joinToString(" ") { "${firstPage + 2 * it} 0 R" }
        pdf.put(2, "<< /Type /Pages /Count $pages /Kids [$kids] $LETTER >>")
        pdf.put(4, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
        pdf.put(5, "<< /Type /ExtGState /BM /Multiply >>")
        val text = (0 until LINES).joinToString("\n") {
            "BT /H 10 Tf 50 ${780 - it * LINE_HEIGHT} Td (Une ligne de texte de la page, sous ses annotations.) Tj ET"
        }
        for (page in 0 until pages) {
            val forms = List(annotations) { firstForm + page * annotations + it }
            forms.forEachIndexed { index, form -> pdf.put(form, appearance(index)) }
            val annots = forms.mapIndexed { index, form -> annotation(index, KINDS[index % KINDS.size], form) }.joinToString(" ")
            val number = firstPage + 2 * page
            val resources = "/Resources << /Font << /H 4 0 R >> >>"
            pdf.put(number, "<< /Type /Page /Parent 2 0 R /Contents ${number + 1} 0 R $resources /Annots [$annots] >>")
            pdf.put(number + 1, ContentPdf.stream(text))
        }
        return pdf
    }

    /**
     * Une page de [annotations] surlignages, chacun son groupe et sa forme : d'une ligne, ou d'un mot ([areWords]), rangés alors
     * sur la page comme les mots d'un texte.
     */
    fun highlights(annotations: Int, areWords: Boolean): HandWrittenPdf {
        val shown = List(annotations) {
            if (areWords) wordHighlight(it) else annotation(it, KINDS.first(), FIRST_HIGHLIGHT + it)
        }.joinToString(" ")
        val pdf = ContentPdf.document("", more = "/Annots [$shown]").put(5, "<< /Type /ExtGState /BM /Multiply >>")
        repeat(annotations) { pdf.put(FIRST_HIGHLIGHT + it, appearance(0)) }
        return pdf
    }

    private fun wordHighlight(index: Int): String {
        val x = 20 + index % WORDS_PER_LINE * WORD
        val y = 780 - index / WORDS_PER_LINE % LINES * LINE_HEIGHT
        val form = FIRST_HIGHLIGHT + index
        return "<< $ANNOTATION /Subtype /Highlight /Rect [$x $y ${x + WORD} ${y + LINE_HEIGHT}] /AP << /N $form 0 R >> >>"
    }

    /** L'annotation [index] d'une page, de sorte [kind], sur une ligne ; son apparence est l'objet [form]. */
    private fun annotation(index: Int, kind: String, form: Int): String {
        val y = 780 - index % LINES * LINE_HEIGHT
        return "<< $ANNOTATION /Subtype /$kind /Rect [50 $y ${50 + LINE} ${y + LINE_HEIGHT}] /AP << /N $form 0 R >> >>"
    }

    /** Une page d'un seul tampon, une photo JPEG d'environ [bytes] octets, écrite dans [file] par PdfBox. */
    fun heavyStamp(bytes: Int, file: File): File = PDDocument().use { document ->
        val page = PDPage(PDRectangle.LETTER).also(document::addPage)
        val image = JPEGFactory.createFromByteArray(document, noise(bytes))
        val form = PDFormXObject(PDStream(document)).apply {
            bBox = PDRectangle(LINE.toFloat(), LINE.toFloat())
            resources = PDResources().apply { put(COSName.getPDFName("Im"), image) }
            contentStream.createOutputStream().use { it.write("$LINE 0 0 $LINE 0 0 cm /Im Do".toByteArray()) }
        }
        val annotation = COSDictionary().apply {
            setName(COSName.SUBTYPE, "Stamp")
            setItem(COSName.RECT, PDRectangle(100f, 100f, LINE.toFloat(), LINE.toFloat()))
            setItem(COSName.AP, COSDictionary().apply { setItem(COSName.N, form.cosObject) })
        }
        page.cosObject.setItem(COSName.ANNOTS, COSArray().apply { add(annotation) })
        document.save(file)
        file
    }

    /** Un JPEG de bruit, d'environ [bytes] octets : sa taille par pixel se mesure sur un petit, puis le côté s'en tire. */
    private fun noise(bytes: Int): ByteArray {
        val trial = jpeg(TRIAL_SIDE).size.toDouble() / (TRIAL_SIDE * TRIAL_SIDE)
        return jpeg(sqrt(bytes / trial).toInt())
    }

    private fun jpeg(side: Int): ByteArray {
        val random = Random(side.toLong())
        val image = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val row = IntArray(side)
        for (y in 0 until side) {
            for (x in 0 until side) row[x] = random.nextInt() or OPAQUE
            image.setPixels(row, 0, side, 0, y, side, 1)
        }
        val encoded = ByteArrayOutputStream()
        check(image.compress(Bitmap.CompressFormat.JPEG, QUALITY, encoded)) { "JPEG non écrit" }
        image.recycle()
        return encoded.toByteArray()
    }

    /** L'apparence de la sorte [index], dans une boîte d'une ligne. */
    private fun appearance(index: Int): String {
        val box = "/BBox [0 0 $LINE $LINE_HEIGHT]"
        return when (KINDS[index % KINDS.size]) {
            "Highlight" -> ContentPdf.stream(
                "/G gs 1 1 0 rg 0 0 $LINE $LINE_HEIGHT re f",
                "$APPEARANCE $box $GROUP /Resources << /ExtGState << /G 5 0 R >> >>",
            )
            "Ink" -> {
                val points = (1..INK_POINTS).joinToString("\n") { "${it * LINE / INK_POINTS} ${it * 7 % LINE_HEIGHT} l" }
                ContentPdf.stream("0 0 1 RG 1 w 0 6 m\n$points\nS", "$APPEARANCE $box /Resources << >>")
            }
            "FreeText" -> ContentPdf.stream(
                "BT /H 9 Tf 2 3 Td (Une note de la marge, de $index caracteres ou presque) Tj ET",
                "$APPEARANCE $box /Resources << /Font << /H 4 0 R >> >>",
            )
            "Stamp" -> ContentPdf.stream(
                "$LINE 0 0 $LINE_HEIGHT 0 0 cm BI /W 32 /H 32 /BPC 8 /CS /G /F /AHx ID ${"7F".repeat(32 * 32)}> EI",
                "$APPEARANCE $box /Resources << >>",
            )
            else -> ContentPdf.stream("1 0 0 RG 1 w 1 1 ${LINE - 2} ${LINE_HEIGHT - 2} re S", "$APPEARANCE $box /Resources << >>")
        }
    }

    private val KINDS = listOf("Highlight", "Ink", "Square", "FreeText", "Stamp")
    private const val FIRST_HIGHLIGHT = 100
    private const val INK_POINTS = 100
    private const val TRIAL_SIDE = 512
    private const val QUALITY = 60
    private const val OPAQUE = 0xFF shl 24
}
