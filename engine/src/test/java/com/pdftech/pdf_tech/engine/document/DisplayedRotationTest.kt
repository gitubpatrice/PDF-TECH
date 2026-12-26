package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSBoolean
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNull
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSObjectKey
import com.tom_roush.pdfbox.cos.COSString
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/**
 * [DisplayedRotation] lit `/Rotate` comme PDFium (`CPDF_Page::GetPageRotation`, `GetPageAttr`), là où PdfBox compte 0
 * pour ce qui n'est pas un multiple de 90 (D-060, décision 6). L'accord avec PdfRenderer même se vérifie sous Android
 * (`RotationOracleTest`) ; ici, chaque règle sur des objets COS, la table d'un `COSDocument` disant ce qui est déclaré.
 */
class DisplayedRotationTest {

    private val document = COSDocument()

    @AfterEach
    fun close() = document.close()

    @Test
    fun `a multiple of 90 is read as is, negative and beyond a turn included`() {
        val rotates = listOf(0, 90, 180, 270, 360, 450, -90, -180, -270, -360, -450)
        val displayed = listOf(0, 90, 180, 270, 0, 90, 270, 180, 90, 0, 270)

        assertShown(rotates, displayed)
    }

    /** Divisé par 90 vers zéro, puis modulo 4 : `/Rotate 100` s'affiche à 90°, `-100` à 270°, `89` à 0°. */
    @Test
    fun `what is not a multiple of 90 is divided toward zero, as PDFium does`() {
        val rotates = listOf(100, 89, 179, 271, 45, -1, -45, -89, -91, -100, -181)
        val displayed = listOf(90, 0, 90, 270, 0, 0, 0, 0, 270, 270, 180)

        assertShown(rotates, displayed)
    }

    @Test
    fun `a real is truncated toward zero`() {
        val cases = mapOf(90.9f to 90, 89.99f to 0, 359.5f to 270, -89.9f to 0, -90.5f to 270, -180.7f to 180)

        cases.forEach { (rotate, shown) ->
            assertWithMessage("/Rotate $rotate").that(shown(page(COSFloat(rotate)))).isEqualTo(shown)
        }
    }

    /**
     * Au-delà d'un `Int`, saturé : `Int.MAX_VALUE` fait 23 860 929 quarts de tour, soit un, et `Int.MIN_VALUE`
     * −23 860 929, soit −1, ramené à trois.
     */
    @Test
    fun `numbers beyond an int saturate`() {
        assertThat(shown(page(COSInteger.get(Long.MAX_VALUE)))).isEqualTo(QUARTER)
        assertThat(shown(page(COSInteger.get(Long.MIN_VALUE)))).isEqualTo(THREE_QUARTERS)
        assertThat(shown(page(COSFloat(1e30f)))).isEqualTo(QUARTER)
        assertThat(shown(page(COSFloat(-1e30f)))).isEqualTo(THREE_QUARTERS)
    }

    /** Le premier `/Rotate` trouvé arrête la remontée, même s'il n'est pas un nombre : il vaut alors 0. */
    @Test
    fun `what is not a number counts 0 and stops the climb`() {
        val values = listOf(
            COSName.getPDFName("R90"),
            COSString("90"),
            COSBoolean.TRUE,
            COSArray().apply { add(QUARTER_INT) },
            COSDictionary(),
            COSNull.NULL,
        )

        values.forEach { value ->
            val page = page(value).apply { setItem(COSName.PARENT, node(COSInteger.get(QUARTER.toLong()))) }
            assertWithMessage("/Rotate $value").that(shown(page)).isEqualTo(0)
        }
    }

    @Test
    fun `a rotation is inherited from the nearest ancestor that has one`() {
        val grandparent = node(COSInteger.get(HALF.toLong()))
        val parent = node(null).apply { setItem(COSName.PARENT, grandparent) }

        assertThat(shown(page(null).apply { setItem(COSName.PARENT, parent) })).isEqualTo(HALF)
        parent.setInt(COSName.ROTATE, QUARTER)
        assertThat(shown(page(null).apply { setItem(COSName.PARENT, parent) })).isEqualTo(QUARTER)
    }

    @Test
    fun `an ancestor need not be of type Pages`() {
        val parent = COSDictionary().apply { setInt(COSName.ROTATE, HALF) }

        assertThat(shown(page(null).apply { setItem(COSName.PARENT, parent) })).isEqualTo(HALF)
    }

    /**
     * Une référence vers un objet que la table ne déclare pas (PdfBox lui donne `COSNull`), ou vers un objet vide
     * (cible nulle) : PDFium ne la résout pas, et remonte.
     */
    @Test
    fun `a reference to nothing lets the climb go on`() {
        val undeclared = numbered(COSNull.NULL, 1)
        val empty = numbered(null, 2).also { declare(2) }

        listOf(undeclared, empty).forEach { reference ->
            val page = page(reference).apply { setItem(COSName.PARENT, node(COSInteger.get(HALF.toLong()))) }
            assertWithMessage("${reference.objectNumber} 0 R").that(shown(page)).isEqualTo(HALF)
        }
    }

    /** Un objet que la table déclare, et qui vaut `null`, est quelque chose pour PDFium : la remontée s'y arrête, à 0. */
    @Test
    fun `a reference to an object declared null stops the climb at 0`() {
        val declaredNull = numbered(COSNull.NULL, 1).also { declare(1) }
        val page = page(declaredNull).apply { setItem(COSName.PARENT, node(COSInteger.get(HALF.toLong()))) }

        assertThat(shown(page)).isEqualTo(0)
    }

    @Test
    fun `a reference to a number is resolved`() {
        val number = numbered(COSInteger.get(THREE_QUARTERS.toLong()), 1).also { declare(1) }

        assertThat(shown(page(number))).isEqualTo(THREE_QUARTERS)
    }

    @Test
    fun `a loop of parents ends, and so does a page that is its own parent`() {
        val first = node(null)
        val second = node(null).apply { setItem(COSName.PARENT, first) }
        first.setItem(COSName.PARENT, second)
        val looping = page(null).apply { setItem(COSName.PARENT, first) }
        val ownParent = page(null).also { it.setItem(COSName.PARENT, it) }

        assertThat(shown(looping)).isEqualTo(0)
        assertThat(shown(ownParent)).isEqualTo(0)
    }

    @Test
    fun `a parent that is not a dictionary ends the climb`() {
        assertThat(shown(page(null).apply { setItem(COSName.PARENT, COSName.PAGES) })).isEqualTo(0)
    }

    /** Chaque entier de [rotates], en `/Rotate` d'une page, s'affiche à la rotation de même rang de [displayed]. */
    private fun assertShown(rotates: List<Int>, displayed: List<Int>) = rotates.zip(displayed).forEach { (rotate, expected) ->
        assertWithMessage("/Rotate $rotate").that(shown(page(COSInteger.get(rotate.toLong())))).isEqualTo(expected)
    }

    private fun shown(page: COSDictionary) = DisplayedRotation(document).of(page)

    /** Une page de `/Rotate` [rotate], sans s'il est nul. */
    private fun page(rotate: COSBase?) = COSDictionary().apply {
        setItem(COSName.TYPE, COSName.PAGE)
        rotate?.let { setItem(COSName.ROTATE, it) }
    }

    /** Un nœud de l'arbre, de `/Rotate` [rotate], sans s'il est nul. */
    private fun node(rotate: COSBase?) = COSDictionary().apply {
        setItem(COSName.TYPE, COSName.PAGES)
        rotate?.let { setItem(COSName.ROTATE, it) }
    }

    /** Une référence numérotée [number] vers [value], dans le dépôt d'objets ; la table ne la déclare pas encore. */
    private fun numbered(value: COSBase?, number: Long): COSObject =
        document.getObjectFromPool(COSObjectKey(number, 0)).apply { setObject(value) }

    private fun declare(number: Long) = document.addXRefTable(mapOf(COSObjectKey(number, 0) to number * OFFSET_STEP))

    private companion object {
        const val QUARTER = 90
        const val HALF = 180
        const val THREE_QUARTERS = 270
        const val OFFSET_STEP = 100L
        val QUARTER_INT: COSInteger = COSInteger.get(QUARTER.toLong())
    }
}
