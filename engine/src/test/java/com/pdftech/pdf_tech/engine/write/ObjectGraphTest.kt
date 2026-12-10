package com.pdftech.pdf_tech.engine.write

import com.google.common.truth.Truth.assertThat
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNull
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSObjectKey
import com.tom_roush.pdfbox.cos.COSString
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * [ObjectGraph] voit les objets comme l'écriture incrémentale de PdfBox les voit (D-060, décision 7) : ce qui a une clé
 * (`COSWriter.prepareIncrement`), les formes en ligne et leurs porteurs, les liens que la règle de [ChangeTracker]
 * remonte. Les objets sont mis dans le dépôt d'un `COSDocument` et déclarés dans sa table, comme au chargement.
 */
class ObjectGraphTest {

    private val document = COSDocument()

    @AfterEach
    fun close() = document.close()

    @Test
    fun `what the table declares has a key, unless it is a number`() {
        val dictionary = declared(COSDictionary(), 1)
        val array = declared(COSArray(), 2)
        val string = declared(COSString("texte"), 3)
        val number = declared(COSInteger.get(NUMBER), 4)

        val graph = graph()

        assertThat(graph.hasKey(dictionary.`object`)).isTrue()
        assertThat(graph.hasKey(array.`object`)).isTrue()
        assertThat(graph.hasKey(string.`object`)).isTrue()
        assertThat(graph.hasKey(number.`object`)).isFalse()
    }

    /** Une référence vers un objet que la table ne déclare pas mène à `COSNull` : numéroté, sans clé. */
    @Test
    fun `an object the table does not declare has no key`() {
        val undeclared = numbered(COSNull.NULL, 1)
        val loose = numbered(COSDictionary(), 2)

        val graph = graph()

        assertThat(graph.hasKey(undeclared.`object`)).isFalse()
        assertThat(graph.hasKey(loose.`object`)).isFalse()
        assertThat(graph.numbered.keys).containsExactly(key(1), key(2))
    }

    @Test
    fun `only dictionaries and arrays have a number by identity`() {
        val dictionary = COSDictionary()
        val array = COSArray()
        declared(dictionary, 1)
        declared(array, 2)
        declared(COSName.PAGE, 3) // un nom est partagé par tout le document : il n'a pas de numéro par identité

        val graph = graph()

        assertThat(graph.keyOf(dictionary)).isEqualTo(key(1))
        assertThat(graph.keyOf(array)).isEqualTo(key(2))
        assertThat(graph.keyOf(COSName.PAGE)).isNull()
        assertThat(graph.dictionary(key(1))).isSameInstanceAs(dictionary)
        assertThat(graph.dictionary(key(2))).isNull()
    }

    /**
     * Ce qui porte un objet annoncé : lui-même s'il est numéroté, et chaque objet numéroté dont la forme en ligne le
     * contient, à travers dictionnaires et tableaux sans numéro, et un tableau numéroté posé directement.
     */
    @Test
    fun `an announced object is carried by itself and by every form that contains it in line`() {
        val inline = COSDictionary()
        val numberedArray = COSArray().apply { add(inline) }
        declared(numberedArray, 1)
        val owner = COSDictionary().apply {
            setItem(COSName.A, COSArray().apply { add(COSDictionary().apply { setItem(COSName.B, inline) }) })
        }
        declared(owner, 2)
        declared(COSDictionary().apply { setItem(COSName.C, numberedArray) }, 3) // tableau numéroté posé directement

        assertThat(graph(inline).carriers).containsExactly(key(1), key(2), key(3))
        assertThat(graph(numberedArray).carriers).containsExactly(key(1), key(3))
    }

    /** Une référence, ou un dictionnaire numéroté posé directement, s'écrit par son numéro : il n'est pas de la forme. */
    @Test
    fun `a reference or a numbered dictionary set directly ends the form`() {
        val target = COSDictionary()
        val reference = declared(target, 1)
        declared(COSDictionary().apply { setItem(COSName.A, reference) }, 2)
        declared(COSDictionary().apply { setItem(COSName.B, target) }, 3)

        assertThat(graph(target).carriers).containsExactly(key(1))
    }

    /** Ce que remonte la règle : les dictionnaires qui désignent un objet qui n'en est pas un, à travers ceux qui n'en sont pas. */
    @Test
    fun `the path from a numbered array climbs to the dictionaries that designate it`() {
        val inner = declared(COSArray(), 1)
        val outer = declared(COSArray().apply { add(inner) }, 2)
        val page = COSDictionary().apply { setItem(COSName.ANNOTS, outer) }
        declared(page, 3)
        val other = COSDictionary().apply { setItem(COSName.A, COSArray().apply { add(inner) }) }
        declared(other, 4)

        val path = graph().pathFromDictionaries(key(1))

        assertThat(path.dictionaries).containsExactly(page, other)
        assertThat(path.between).containsExactly(key(2))
    }

    /** Un dictionnaire n'a pas de chemin à remonter : il se passe lui-même. Seuls les autres objets ont des liens. */
    @Test
    fun `no link is kept to a dictionary`() {
        val target = declared(COSDictionary(), 1)
        declared(COSDictionary().apply { setItem(COSName.A, target) }, 2)

        assertThat(graph().pathFromDictionaries(key(1)).dictionaries).isEmpty()
    }

    /** Des objets sans numéro qui se désignent en boucle : chaque forme s'arrête. */
    @Test
    fun `a loop of objects without number ends each form`() {
        val first = COSDictionary()
        val second = COSArray().apply { add(first) }
        first.setItem(COSName.A, second)
        declared(COSDictionary().apply { setItem(COSName.B, first) }, 1)
        var calls = 0

        // Un parcours qui ne s'arrêterait pas échoue ici plutôt que de tourner sans fin.
        val graph = ObjectGraph.of(document, listOf(second)) { check(++calls < BOUND) }

        assertThat(graph.carriers).containsExactly(key(1))
    }

    @Test
    fun `a form deeper than any stack is walked without recursion`() {
        val leaf = COSDictionary()
        var top: COSBase = leaf
        repeat(DEPTH) { top = COSArray().apply { add(top) } }
        declared(COSDictionary().apply { setItem(COSName.A, top) }, 1)

        assertThat(graph(leaf).carriers).containsExactly(key(1))
    }

    @Test
    fun `the walk calls its checkpoint at every object and every value, and stops with it`() {
        declared(COSDictionary().apply { setItem(COSName.A, COSArray().apply { add(COSInteger.ONE) }) }, 1)
        declared(COSArray(), 2)
        var calls = 0

        ObjectGraph.of(document, emptyList()) { calls++ }

        assertThat(calls).isEqualTo(OBJECTS_AND_VALUES)
        assertThrows<IllegalStateException> { ObjectGraph.of(document, emptyList()) { error("annulé") } }
    }

    private fun graph(vararg touched: COSBase) = ObjectGraph.of(document, touched.toList()) {}

    /** [value], numéroté [number] dans le dépôt d'objets, sans que la table le déclare. */
    private fun numbered(value: COSBase, number: Long): COSObject =
        document.getObjectFromPool(key(number)).apply { setObject(value) }

    /** [value], numéroté [number] et déclaré par la table. */
    private fun declared(value: COSBase, number: Long): COSObject = numbered(value, number).also {
        document.addXRefTable(mapOf(key(number) to number * OFFSET_STEP))
    }

    private companion object {
        const val NUMBER = 42L
        const val OFFSET_STEP = 100L
        const val DEPTH = 100_000
        const val BOUND = 100

        /** Deux objets, et deux valeurs : le tableau du premier, et l'entier de ce tableau ; le second est vide. */
        const val OBJECTS_AND_VALUES = 4

        fun key(number: Long) = COSObjectKey(number, 0)
    }
}
