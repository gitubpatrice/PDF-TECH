package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNull
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSObjectKey
import com.tom_roush.pdfbox.cos.COSStream
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Ce que PdfBox n'a pas pu lire (D-060, décision 1), sur des graphes construits objet par objet : une cible nulle et la
 * table telle que PdfBox la tient (une position négative, l'opposé du numéro du flux d'objets). Que l'analyse laisse
 * bien ces cibles nulles se prouve sous Android (`PdfBoxLossTest`) : sous la JVM, le journal de PdfBox lève.
 */
class UnreadObjectsTest {
    private val xref = HashMap<COSObjectKey, Long>()

    @Test
    fun `a reference to a member of an object stream that PdfBox did not read is found`() {
        val root = dictionary(COSName.PAGES to member(number = 5, target = null))

        assertThat(unread(root)).isTrue()
    }

    @Test
    fun `an object written in place that stayed empty is null for every reader, and no loss`() {
        val root = dictionary(COSName.PAGES to written(number = 5, target = null))

        assertThat(unread(root)).isFalse()
    }

    @Test
    fun `an object the table does not declare is null by the norm, and no loss`() {
        val root = dictionary(COSName.PAGES to COSObject(COSNull.NULL).numbered(5))

        assertThat(unread(root)).isFalse()
    }

    /** PDFium lit l'objet 5 par son numéro ; PdfBox n'y trouve rien (D-061, E4, D11). */
    @Test
    fun `a reference to a generation the table does not declare for its number is found`() {
        written(number = 5, target = COSDictionary())
        val otherGeneration = COSObject(COSNull.NULL).numbered(5).apply { generationNumber = 1 }

        assertThat(unread(dictionary(COSName.PAGES to otherGeneration))).isTrue()
    }

    @Test
    fun `the walk goes through references, dictionaries, arrays and the dictionary of a stream`() {
        val stream = COSStream().apply { setItem(COSName.RESOURCES, member(number = 9, target = null)) }
        val root = dictionary(COSName.PAGES to COSArray().apply { add(dictionary(COSName.CONTENTS to written(7, stream))) })

        assertThat(unread(root)).isTrue()
    }

    @Test
    fun `every root is walked`() {
        val sound = dictionary(COSName.PAGES to written(2, COSDictionary()))
        val info = dictionary(COSName.TITLE to member(number = 6, target = null))

        assertThat(UnreadObjects.anyUnder(listOf(sound, null, info), xref) {}).isTrue()
    }

    @Test
    fun `references that loop are walked once`() {
        val first = written(2, null)
        val second = written(3, dictionary(COSName.PARENT to first))
        first.setObject(dictionary(COSName.KIDS to second))

        var calls = 0
        // Un parcours qui ne s'arrêterait pas échoue ici plutôt que de tourner sans fin.
        val found = UnreadObjects.anyUnder(listOf(dictionary(COSName.PAGES to first)), xref) { check(++calls < BOUND) }

        assertThat(found).isFalse()
    }

    @Test
    fun `arrays nested deeper than any stack are walked without recursion`() {
        var nested = COSArray().apply { add(member(number = 5, target = null)) }
        repeat(DEPTH) { nested = COSArray().apply { add(nested) } }

        assertThat(unread(dictionary(COSName.KIDS to nested))).isTrue()
    }

    @Test
    fun `the walk calls its checkpoint and stops with it`() {
        val root = dictionary(COSName.PAGES to written(2, COSDictionary()))
        var calls = 0

        UnreadObjects.anyUnder(listOf(root), xref) { calls++ }
        assertThat(calls).isGreaterThan(0)

        assertThrows<IllegalStateException> { UnreadObjects.anyUnder(listOf(root), xref) { error("annulé") } }
    }

    private fun unread(root: COSDictionary) = UnreadObjects.anyUnder(listOf(root), xref) {}

    /** L'objet [number], que la table place dans le flux d'objets 4. */
    private fun member(number: Long, target: COSBase?) = COSObject(target).numbered(number).also {
        xref[COSObjectKey(number, 0)] = -STREAM
    }

    /** L'objet [number], que la table place à une position du fichier. */
    private fun written(number: Long, target: COSBase?) = COSObject(target).numbered(number).also {
        xref[COSObjectKey(number, 0)] = OFFSET
    }

    private fun COSObject.numbered(number: Long) = apply { objectNumber = number }

    private fun dictionary(vararg entries: Pair<COSName, COSBase>) =
        COSDictionary().apply { entries.forEach { (key, value) -> setItem(key, value) } }

    private companion object {
        const val STREAM = 4L
        const val OFFSET = 15L
        const val DEPTH = 100_000
        const val BOUND = 100
    }
}
