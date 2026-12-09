package com.pdftech.pdf_tech.engine.write

import com.google.common.truth.Truth.assertThat
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSObjectKey
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.cos.COSUpdateInfo
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Un petit document en objets COS, numérotés comme PdfBox les numérote au chargement : catalogue (1), arbre des pages
 * (2), page (3), tableau `/Annots` numéroté (4), annotation (5), flux de contenu (6).
 */
class ChangeTrackerTest {

    private val annotation =
        dictionary(COSName.SUBTYPE to COSName.getPDFName("Text"), COSName.CONTENTS to COSString("a"))
    private val annots = COSArray()
    private val content = COSStream()
    private val page = dictionary(COSName.TYPE to COSName.PAGE)
    private val pages = dictionary(COSName.TYPE to COSName.PAGES, COSName.COUNT to COSInteger.ONE)
    private val catalog = dictionary(COSName.TYPE to COSName.CATALOG)
    private val objects: List<COSObject> = listOf(catalog, pages, page, annots, annotation, content)
        .mapIndexed { index, value -> holder(value, index + 1L) }

    init {
        content.createRawOutputStream().use { it.write("0 0 m".toByteArray()) }
        annots.add(objects[4])
        catalog.setItem(COSName.PAGES, objects[1])
        pages.setItem(COSName.KIDS, COSArray().apply { add(objects[2]) })
        page.setItem(COSName.PARENT, objects[1])
        page.setItem(COSName.ANNOTS, objects[3])
        page.setItem(COSName.CONTENTS, objects[5])
    }

    @Test
    fun `sees nothing when nothing changed`() {
        val tracker = ChangeTracker.snapshot(objects, uncancelled)

        assertThat(tracker.changes(objects, uncancelled).keys).isEmpty()
    }

    @Test
    fun `passes a changed dictionary without flagging it`() {
        val tracker = ChangeTracker.snapshot(objects, uncancelled)
        page.setInt(COSName.ROTATE, 90)

        val changes = tracker.changes(objects, uncancelled)

        assertThat(changes.keys).containsExactly(key(3))
        assertThat(changes.dictionaries.toList()).containsExactly(page)
        // Passé ET marqué, PdfBox l'écrirait deux fois : une fois d'office, une fois quand un objet écrit le désigne.
        assertThat(flagged()).isEmpty()
    }

    @Test
    fun `lowers every flag it did not set`() {
        val tracker = ChangeTracker.snapshot(objects, uncancelled)
        pages.isNeedToBeUpdated = true
        objects[2].isNeedToBeUpdated = true
        page.setInt(COSName.ROTATE, 90)

        tracker.changes(objects, uncancelled)

        assertThat(flagged()).isEmpty()
    }

    @Test
    fun `a new object attached to a numbered one changes that one`() {
        val tracker = ChangeTracker.snapshot(objects, uncancelled)
        val note = dictionary(COSName.SUBTYPE to COSName.getPDFName("Text"))
        note.setItem(COSName.P, page) // un objet numéroté posé directement : écrit en référence par PdfBox
        annotation.setItem(COSName.getPDFName("Popup"), note)

        assertThat(tracker.changes(objects, uncancelled).keys).containsExactly(key(5))
    }

    @Test
    fun `a changed numbered array brings the dictionary that designates it`() {
        val tracker = ChangeTracker.snapshot(objects, uncancelled)
        annots.add(dictionary(COSName.SUBTYPE to COSName.getPDFName("Square")))

        val changes = tracker.changes(objects, uncancelled)

        assertThat(changes.keys).containsExactly(key(4))
        assertThat(changes.dictionaries.toList()).containsExactly(page)
        assertThat(flagged()).containsExactly("objet 4", "porteur 4")
    }

    @Test
    fun `flags each numbered object between a changed array and its dictionary`() {
        val outer = COSArray()
        val outerHolder = holder(outer, 7)
        outer.add(objects[3])
        page.setItem(COSName.ANNOTS, outerHolder) // la page → tableau 7 → tableau 4 → annotation 5
        val all = objects + outerHolder
        val tracker = ChangeTracker.snapshot(all, uncancelled)
        annots.add(dictionary(COSName.SUBTYPE to COSName.getPDFName("Square")))

        val changes = tracker.changes(all, uncancelled)

        assertThat(changes.keys).containsExactly(key(4))
        assertThat(changes.dictionaries.toList()).containsExactly(page)
        assertThat(flagged(all)).containsExactly("objet 4", "porteur 4", "objet 7", "porteur 7")
    }

    @Test
    fun `sees new bytes in a stream`() {
        val tracker = ChangeTracker.snapshot(objects, uncancelled)
        content.createRawOutputStream().use { it.write("1 1 m".toByteArray()) }

        assertThat(tracker.changes(objects, uncancelled).keys).containsExactly(key(6))
    }

    @Test
    fun `reads a stream to its last byte, past the first piece`() {
        val long = ByteArray(LONG_STREAM_BYTES) { (it % 251).toByte() }
        content.createRawOutputStream().use { it.write(long) }
        val tracker = ChangeTracker.snapshot(objects, uncancelled)
        long[long.lastIndex] = (long.last() + 1).toByte()
        content.createRawOutputStream().use { it.write(long) }

        assertThat(tracker.changes(objects, uncancelled).keys).containsExactly(key(6))
    }

    @Test
    fun `a reference and the numbered dictionary itself are the same thing`() {
        val tracker = ChangeTracker.snapshot(objects, uncancelled)
        page.setItem(COSName.PARENT, pages) // au lieu du COSObject : PdfBox écrit « 2 0 R » dans les deux cas

        assertThat(tracker.changes(objects, uncancelled).keys).isEmpty()
    }

    @Test
    fun `the order of the keys does not matter`() {
        val tracker = ChangeTracker.snapshot(objects, uncancelled)
        val type = page.getItem(COSName.TYPE)
        page.removeItem(COSName.TYPE)
        page.setItem(COSName.TYPE, type)

        assertThat(tracker.changes(objects, uncancelled).keys).isEmpty()
    }

    @Test
    fun `new objects that designate each other do not loop`() {
        val tracker = ChangeTracker.snapshot(objects, uncancelled)
        val first = COSDictionary()
        val second = COSDictionary()
        first.setItem(COSName.NEXT, second)
        second.setItem(COSName.PREV, first)
        page.setItem(COSName.getPDFName("Essai"), first)

        assertThat(tracker.changes(objects, uncancelled).keys).containsExactly(key(3))
    }

    @Test
    fun `the same value written differently is a change`() {
        val tracker = ChangeTracker.snapshot(objects, uncancelled)
        annotation.setItem(COSName.CONTENTS, COSName.getPDFName("a")) // un nom n'est pas une chaîne

        assertThat(tracker.changes(objects, uncancelled).keys).containsExactly(key(5))
    }

    /** Un gros document s'annule pendant l'empreinte : à chaque objet, avant et après la modification. */
    @Test
    fun `each object it fingerprints is a checkpoint`() {
        var calls = 0
        val counting: () -> Unit = { calls++ }

        val tracker = ChangeTracker.snapshot(objects, counting)
        assertThat(calls).isEqualTo(objects.size)
        tracker.changes(objects, counting)
        assertThat(calls).isEqualTo(2 * objects.size)

        assertThrows<IllegalStateException> { ChangeTracker.snapshot(objects) { error("annulée") } }
    }

    /** Les drapeaux `needToBeUpdated` posés, sur les objets et sur leurs porteurs `COSObject`. */
    private fun flagged(holders: List<COSObject> = objects): List<String> = holders.flatMap { holder ->
        listOfNotNull(
            "objet ${holder.objectNumber}".takeIf { (holder.getObject() as COSUpdateInfo).isNeedToBeUpdated },
            "porteur ${holder.objectNumber}".takeIf { holder.isNeedToBeUpdated },
        )
    }

    private companion object {
        /** Une tâche jamais annulée. */
        val uncancelled: () -> Unit = {}

        /** Plus de deux morceaux de lecture de [ChangeTracker], et pas un multiple de leur taille. */
        const val LONG_STREAM_BYTES = 150_001

        fun key(number: Long) = COSObjectKey(number, 0)

        fun holder(value: COSBase, number: Long) = COSObject(value).apply {
            objectNumber = number
            generationNumber = 0
        }

        fun dictionary(vararg items: Pair<COSName, COSBase>) =
            COSDictionary().apply { items.forEach { (name, value) -> setItem(name, value) } }
    }
}
