package com.pdftech.pdf_tech.engine.write

import com.google.common.truth.Truth.assertThat
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSObjectKey
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.cos.COSUpdateInfo
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Un petit document en objets COS, dans le dépôt d'objets d'un `COSDocument` comme PdfBox les y met au chargement :
 * catalogue (1), arbre des pages (2), page (3), tableau `/Annots` numéroté (4), annotation (5), flux de contenu (6).
 */
class ChangeTrackerTest {

    private val document = COSDocument()
    private val annotation =
        dictionary(COSName.SUBTYPE to COSName.getPDFName("Text"), COSName.CONTENTS to COSString("a"))
    private val annots = COSArray()
    private val content = COSStream()
    private val page = dictionary(COSName.TYPE to COSName.PAGE)
    private val pages = dictionary(COSName.TYPE to COSName.PAGES, COSName.COUNT to COSInteger.ONE)
    private val catalog = dictionary(COSName.TYPE to COSName.CATALOG)
    private val objects: List<COSObject> = listOf(catalog, pages, page, annots, annotation, content)
        .mapIndexed { index, value -> numbered(value, index + 1L) }

    init {
        content.createRawOutputStream().use { it.write("0 0 m".toByteArray()) }
        annots.add(objects[4])
        catalog.setItem(COSName.PAGES, objects[1])
        pages.setItem(COSName.KIDS, COSArray().apply { add(objects[2]) })
        page.setItem(COSName.PARENT, objects[1])
        page.setItem(COSName.ANNOTS, objects[3])
        page.setItem(COSName.CONTENTS, objects[5])
    }

    @AfterEach
    fun close() = document.close()

    @Test
    fun `sees nothing when nothing changed`() {
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)

        assertThat(tracker.changes(graph(), uncancelled).keys).isEmpty()
    }

    @Test
    fun `passes a changed dictionary without flagging it`() {
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        page.setInt(COSName.ROTATE, 90)

        val changes = tracker.changes(graph(), uncancelled)

        assertThat(changes.keys).containsExactly(key(3))
        assertThat(changes.dictionaries.toList()).containsExactly(page)
        // Passé ET marqué, PdfBox l'écrirait deux fois : une fois d'office, une fois quand un objet écrit le désigne.
        assertThat(flagged()).isEmpty()
    }

    @Test
    fun `lowers every flag it did not set`() {
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        pages.isNeedToBeUpdated = true
        objects[2].isNeedToBeUpdated = true
        page.setInt(COSName.ROTATE, 90)

        tracker.changes(graph(), uncancelled)

        assertThat(flagged()).isEmpty()
    }

    @Test
    fun `a new object attached to a numbered one changes that one`() {
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        val note = dictionary(COSName.SUBTYPE to COSName.getPDFName("Text"))
        note.setItem(COSName.P, page) // un objet numéroté posé directement : écrit en référence par PdfBox
        annotation.setItem(COSName.getPDFName("Popup"), note)

        assertThat(tracker.changes(graph(), uncancelled).keys).containsExactly(key(5))
    }

    @Test
    fun `a changed numbered array brings the dictionary that designates it`() {
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        annots.add(dictionary(COSName.SUBTYPE to COSName.getPDFName("Square")))

        val changes = tracker.changes(graph(), uncancelled)

        assertThat(changes.keys).containsExactly(key(4))
        assertThat(changes.dictionaries.toList()).containsExactly(page)
        assertThat(flagged()).containsExactly("objet 4", "porteur 4")
    }

    @Test
    fun `flags each numbered object between a changed array and its dictionary`() {
        val outer = COSArray()
        val outerHolder = numbered(outer, 7)
        outer.add(objects[3])
        page.setItem(COSName.ANNOTS, outerHolder) // la page → tableau 7 → tableau 4 → annotation 5
        val all = objects + outerHolder
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        annots.add(dictionary(COSName.SUBTYPE to COSName.getPDFName("Square")))

        val changes = tracker.changes(graph(), uncancelled)

        assertThat(changes.keys).containsExactly(key(4))
        assertThat(changes.dictionaries.toList()).containsExactly(page)
        assertThat(flagged(all)).containsExactly("objet 4", "porteur 4", "objet 7", "porteur 7")
    }

    @Test
    fun `sees new bytes in a stream`() {
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        content.createRawOutputStream().use { it.write("1 1 m".toByteArray()) }

        assertThat(tracker.changes(graph(), uncancelled).keys).containsExactly(key(6))
    }

    @Test
    fun `reads a stream to its last byte, past the first piece`() {
        val long = ByteArray(LONG_STREAM_BYTES) { (it % 251).toByte() }
        content.createRawOutputStream().use { it.write(long) }
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        long[long.lastIndex] = (long.last() + 1).toByte()
        content.createRawOutputStream().use { it.write(long) }

        assertThat(tracker.changes(graph(), uncancelled).keys).containsExactly(key(6))
    }

    /** L'empreinte passe par blocs : ce qui finit la forme, dans le dernier, compte autant que ce qui la commence. */
    @Test
    fun `sees a change at the end of a form longer than a block`() {
        repeat(MANY_VALUES) { annots.add(COSInteger.get(it.toLong())) }
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        annots.set(annots.size() - 1, COSInteger.get(-1))

        assertThat(tracker.changes(graph(), uncancelled).keys).containsExactly(key(4))
    }

    /** Une feuille plus longue qu'un bloc entre dans l'empreinte sans y passer : jusqu'à son dernier octet. */
    @Test
    fun `sees a change at the end of a leaf longer than a block`() {
        val long = ByteArray(LONG_LEAF_BYTES) { 'a'.code.toByte() }
        annotation.setItem(COSName.CONTENTS, COSString(long))
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        long[long.lastIndex] = 'b'.code.toByte()
        annotation.setItem(COSName.CONTENTS, COSString(long))

        assertThat(tracker.changes(graph(), uncancelled).keys).containsExactly(key(5))
    }

    @Test
    fun `a reference to another object is a change`() {
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        page.setItem(COSName.PARENT, objects[0])

        assertThat(tracker.changes(graph(), uncancelled).keys).containsExactly(key(3))
    }

    @Test
    fun `a reference and the numbered dictionary itself are the same thing`() {
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        page.setItem(COSName.PARENT, pages) // au lieu du COSObject : PdfBox écrit « 2 0 R » dans les deux cas

        assertThat(tracker.changes(graph(), uncancelled).keys).isEmpty()
    }

    /**
     * `COSWriter` écrit les dictionnaires passés dans l'ordre où l'ensemble les rend : celui de leurs numéros, pour
     * qu'une même demande écrive deux fois la même révision. Des pages numérotées à rebours de leur ajout.
     */
    @Test
    fun `passes the changed dictionaries in the order of their numbers`() {
        val kids = pages.getDictionaryObject(COSName.KIDS) as COSArray
        val added = (MANY_PAGES downTo 1).map { index ->
            dictionary(COSName.TYPE to COSName.PAGE).also { kids.add(numbered(it, objects.size + index.toLong())) }
        }
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        added.forEach { it.setInt(COSName.ROTATE, 90) }

        assertThat(tracker.changes(graph(), uncancelled).dictionaries.toList())
            .containsExactlyElementsIn(added.reversed()).inOrder()
    }

    @Test
    fun `the order of the keys does not matter`() {
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        val type = page.getItem(COSName.TYPE)
        page.removeItem(COSName.TYPE)
        page.setItem(COSName.TYPE, type)

        assertThat(tracker.changes(graph(), uncancelled).keys).isEmpty()
    }

    @Test
    fun `new objects that designate each other do not loop`() {
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        val first = COSDictionary()
        val second = COSDictionary()
        first.setItem(COSName.NEXT, second)
        second.setItem(COSName.PREV, first)
        page.setItem(COSName.getPDFName("Essai"), first)

        assertThat(tracker.changes(graph(), uncancelled).keys).containsExactly(key(3))
    }

    @Test
    fun `the same value written differently is a change`() {
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        annotation.setItem(COSName.CONTENTS, COSName.getPDFName("a")) // un nom n'est pas une chaîne

        assertThat(tracker.changes(graph(), uncancelled).keys).containsExactly(key(5))
    }

    /** Un réel s'écrit par son texte : un autre texte change le fichier, même quand sa valeur en `float` est la même. */
    @Test
    fun `a real written differently is a change, even when it reads the same`() {
        page.setItem(SCALE, COSFloat("1.0"))
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        val closer = COSFloat("1.00000001")
        page.setItem(SCALE, closer)

        assertThat(closer.floatValue()).isEqualTo(1.0f)
        assertThat(tracker.changes(graph(), uncancelled).keys).containsExactly(key(3))
    }

    /** Une chaîne passée en hexadécimal s'écrit autrement : c'est un changement. */
    @Test
    fun `a string turned to hexadecimal is a change`() {
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        (annotation.getItem(COSName.CONTENTS) as COSString).setForceHexForm(true)

        assertThat(tracker.changes(graph(), uncancelled).keys).containsExactly(key(5))
    }

    /** L'outil annonce une page numérotée : elle est passée, comme son changement la ferait passer. */
    @Test
    fun `an announced numbered dictionary is passed itself`() {
        val predicted = ChangeTracker.predicted(graph(page))

        assertThat(predicted.keys).containsExactly(key(3))
        assertThat(predicted.dictionaries.toList()).containsExactly(page)
        assertThat(predicted.flagged).isEmpty()
    }

    /** Une page écrite en ligne dans les `/Kids` de son parent : c'est le parent qui la porte, et qui s'écrit. */
    @Test
    fun `an announced object written in line is carried by the numbered object that contains it`() {
        val inline = dictionary(COSName.TYPE to COSName.PAGE)
        (pages.getDictionaryObject(COSName.KIDS) as COSArray).add(inline)

        val predicted = ChangeTracker.predicted(graph(inline))

        assertThat(predicted.keys).containsExactly(key(2))
        assertThat(predicted.dictionaries.toList()).containsExactly(pages)
    }

    /** Un tableau numéroté annoncé : marqué, et la page qui le désigne passée, par la règle même des changements. */
    @Test
    fun `an announced numbered array is flagged and brings the dictionary that designates it`() {
        val predicted = ChangeTracker.predicted(graph(annots))

        assertThat(predicted.keys).containsExactly(key(4))
        assertThat(predicted.dictionaries.toList()).containsExactly(page)
        assertThat(predicted.flagged).containsExactly(key(4))
        assertThat(flagged()).isEmpty() // la prévision ne pose aucun drapeau
    }

    /** Un dictionnaire sans numéro que deux objets numérotés écrivent en ligne : les deux le portent. */
    @Test
    fun `an object written in line in two numbered objects is carried by both`() {
        val shared = dictionary(COSName.SUBTYPE to COSName.getPDFName("Partage"))
        page.setItem(COSName.getPDFName("Essai"), shared)
        annotation.setItem(COSName.getPDFName("Essai"), shared)

        assertThat(ChangeTracker.predicted(graph(shared)).keys).containsExactly(key(3), key(5))
    }

    /** Ce qu'un outil fait écrire en changeant ce qu'il a annoncé, sa prévision le contient. */
    @Test
    fun `the prediction of what a tool announces covers what its change makes written`() {
        val predicted = ChangeTracker.predicted(graph(page, annots))
        val tracker = ChangeTracker.snapshot(graph(), uncancelled)
        page.setInt(COSName.ROTATE, 90)
        annots.add(dictionary(COSName.SUBTYPE to COSName.getPDFName("Square")))

        assertThat(predicted.covers(tracker.changes(graph(), uncancelled))).isTrue()
    }

    /** Un objet changé hors de l'annonce : un dictionnaire passé, ou un objet marqué, que la prévision n'a pas. */
    @Test
    fun `a change outside what the tool announced is not covered`() {
        val predicted = ChangeTracker.predicted(graph(page))
        val beforePages = ChangeTracker.snapshot(graph(), uncancelled)
        pages.setInt(COSName.COUNT, 2)
        assertThat(predicted.covers(beforePages.changes(graph(), uncancelled))).isFalse()

        pages.setInt(COSName.COUNT, 1)
        val beforeAnnots = ChangeTracker.snapshot(graph(), uncancelled)
        annots.add(dictionary(COSName.SUBTYPE to COSName.getPDFName("Square")))
        // La page est passée des deux côtés ; le tableau, marqué, ne l'est que d'un.
        assertThat(predicted.covers(beforeAnnots.changes(graph(), uncancelled))).isFalse()
    }

    /**
     * Un gros document s'annule pendant l'empreinte : à chaque objet, et à chaque morceau d'un flux lu (ici le flux de
     * contenu, d'un seul morceau), avant et après la modification.
     */
    @Test
    fun `each object it fingerprints is a checkpoint`() {
        var calls = 0
        val counting: () -> Unit = { calls++ }

        val tracker = ChangeTracker.snapshot(graph(), counting)
        assertThat(calls).isEqualTo(objects.size + 1)
        tracker.changes(graph(), counting)
        assertThat(calls).isEqualTo(2 * (objects.size + 1))

        assertThrows<IllegalStateException> { ChangeTracker.snapshot(graph()) { error("annulée") } }
    }

    /** Un seul flux peut peser des centaines de mégaoctets : chaque morceau qu'elle en lit est un point d'annulation. */
    @Test
    fun `each piece of a stream it reads is a checkpoint`() {
        content.createRawOutputStream().use { it.write(ByteArray(LONG_STREAM_BYTES)) }
        var calls = 0

        ChangeTracker.snapshot(graph()) { calls++ }

        assertThat(calls).isAtLeast(objects.size + LONG_STREAM_PIECES)
    }

    /** Le graphe du document tel qu'il est, avec les porteurs de [touched]. */
    private fun graph(vararg touched: COSBase) = ObjectGraph.of(document, touched.toList(), uncancelled)

    /** [value], numéroté [number] dans le dépôt d'objets du document. */
    private fun numbered(value: COSBase, number: Long): COSObject =
        document.getObjectFromPool(key(number)).apply { setObject(value) }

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
        const val LONG_STREAM_PIECES = 3

        /** Des entiers dont la forme tient en plusieurs blocs de l'empreinte (8 Kio), le dernier entamé. */
        const val MANY_VALUES = 5_001

        /** Une chaîne plus longue qu'un bloc de l'empreinte. */
        const val LONG_LEAF_BYTES = 20_000

        /** Assez de pages pour qu'un ordre de hasard ne tombe pas sur celui des numéros. */
        const val MANY_PAGES = 12

        val SCALE: COSName = COSName.getPDFName("Echelle")

        fun key(number: Long) = COSObjectKey(number, 0)

        fun dictionary(vararg items: Pair<COSName, COSBase>) =
            COSDictionary().apply { items.forEach { (name, value) -> setItem(name, value) } }
    }
}
