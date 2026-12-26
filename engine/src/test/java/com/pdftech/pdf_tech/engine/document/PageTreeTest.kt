package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNull
import com.tom_roush.pdfbox.cos.COSObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Le parcours des pages du moteur, celui de PdfRenderer (D-060, décision 5), sur des arbres construits objet par objet. */
class PageTreeTest {

    @Test
    fun `pages come in the order of the document, depth first, through references or in line`() {
        val pages = List(FOUR) { page() }
        val root = node(pages[0], reference(node(pages[1], reference(pages[2]))), pages[3])

        val tree = PageTree.of(catalog(root)) {}

        assertThat(tree.slots).containsExactlyElementsIn(pages).inOrder()
        assertThat(tree.pages).containsExactlyElementsIn(pages).inOrder()
    }

    @Test
    fun `a page that two parents designate takes two slots and is one page`() {
        val (shared, other) = List(2) { page() }
        val root = node(reference(shared), node(other, reference(shared)))

        val tree = PageTree.of(catalog(root)) {}

        assertThat(tree.slots).containsExactly(shared, other, shared).inOrder()
        assertThat(tree.pages).containsExactly(shared, other).inOrder()
    }

    @Test
    fun `a node that two parents designate is walked once`() {
        val page = page()
        val shared = node(page)
        val root = node(reference(shared), reference(shared))

        assertThat(PageTree.of(catalog(root)) {}.slots).containsExactly(page)
    }

    @Test
    fun `a tree that loops stops`() {
        val page = page()
        val root = node(page)
        val inner = node(page())
        (inner.getDictionaryObject(COSName.KIDS) as COSArray).add(reference(root))
        (root.getDictionaryObject(COSName.KIDS) as COSArray).add(reference(inner))

        var calls = 0
        // Un parcours qui ne s'arrêterait pas échoue ici plutôt que de tourner sans fin.
        assertThat(PageTree.of(catalog(root)) { check(++calls < BOUND) }.slots).hasSize(2)
    }

    /**
     * Un enfant dont `/Kids` n'est pas un tableau est une page sous Android 8, et n'en est pas une sous Android 14 : le
     * moteur le compte, pour qu'un outil qui change toutes les pages n'en laisse aucune (D-061, E4 : `PageTreeOracleTest`).
     */
    @Test
    fun `a node is any dictionary with an array of kids, a page any other dictionary, whatever its type`() {
        val untyped = COSDictionary()
        val pagesWithoutKids = COSDictionary().apply { setItem(COSName.TYPE, COSName.PAGES) }
        val kidsNotAnArray = page().apply { setItem(COSName.KIDS, COSInteger.ONE) }
        val leaf = page()
        val pageWithKids = node(leaf).apply { setItem(COSName.TYPE, COSName.PAGE) }
        val root = node(untyped, pagesWithoutKids, kidsNotAnArray, pageWithKids)

        assertThat(PageTree.of(catalog(root)) {}.slots)
            .containsExactly(untyped, pagesWithoutKids, kidsNotAnArray, leaf).inOrder()
    }

    /** Comme PdfRenderer l'affiche (D-061, E4, D9 : `PageTreeOracleTest`). */
    @Test
    fun `a root without kids is the only page`() {
        val root = COSDictionary().apply { setItem(COSName.TYPE, COSName.PAGES) }
        assertThat(PageTree.of(catalog(root)) {}.slots).containsExactly(root)

        root.setInt(COSName.COUNT, 0)
        assertThat(PageTree.of(catalog(root)) {}.slots).containsExactly(root)
    }

    @Test
    fun `a root whose kids are not an array is the only page when its count is positive`() {
        val root = page().apply { setItem(COSName.KIDS, reference(page())) }
        assertThat(PageTree.of(catalog(root)) {}.slots).isEmpty()

        listOf(0, -1, PDFIUM_PAGE_LIMIT).forEach { count ->
            root.setInt(COSName.COUNT, count)
            assertThat(PageTree.of(catalog(root)) {}.slots).isEmpty()
        }
        listOf(1, PDFIUM_PAGE_LIMIT - 1).forEach { count ->
            root.setInt(COSName.COUNT, count)
            assertThat(PageTree.of(catalog(root)) {}.slots).containsExactly(root)
        }
    }

    @Test
    fun `a root with an empty array of kids has no page, whatever its count`() {
        val root = node().apply { setInt(COSName.COUNT, 1) }

        assertThat(PageTree.of(catalog(root)) {}.slots).isEmpty()
    }

    @Test
    fun `what is not a dictionary is no page`() {
        val page = page()
        val root = node(COSInteger.ONE, COSNull.NULL, COSName.PAGE, COSObject(null), reference(COSNull.NULL), page)

        assertThat(PageTree.of(catalog(root)) {}.slots).containsExactly(page)
    }

    @Test
    fun `a catalog without a tree of pages has no page`() {
        assertThat(PageTree.of(COSDictionary()) {}.slots).isEmpty()
        val notADictionary = COSDictionary().apply { setItem(COSName.PAGES, COSInteger.ONE) }
        assertThat(PageTree.of(notADictionary) {}.slots).isEmpty()
    }

    @Test
    fun `a tree deeper than any stack is walked without recursion`() {
        val page = page()
        var root = node(page)
        repeat(DEPTH) { root = node(reference(root)) }

        assertThat(PageTree.of(catalog(root)) {}.slots).containsExactly(page)
    }

    @Test
    fun `the walk calls its checkpoint at every child and stops with it`() {
        val root = node(page(), node(page(), page()))
        var calls = 0

        PageTree.of(catalog(root)) { calls++ }
        assertThat(calls).isEqualTo(CHILDREN)

        assertThrows<IllegalStateException> { PageTree.of(catalog(root)) { error("annulé") } }
    }

    /** Un arbre régulier (D-062, conception de B.4, point 8) : la visionneuse en relie les rangs à ceux de PdfRenderer. */
    @Test
    fun `a tree whose nodes count their pages and reach each once is regular`() {
        val root = counted(THREE, page(), reference(counted(2, reference(page()), page())))

        val tree = PageTree.of(catalog(root)) {}

        assertThat(tree.slots).hasSize(THREE)
        assertThat(tree.regular).isTrue()
    }

    /** Chaque anomalie que les versions de PdfRenderer lisent autrement que ce parcours, ou entre elles. */
    @Test
    fun `every anomaly of the tree makes it irregular`() {
        val shared = page()
        val sharedNode = counted(1, page())
        val kidsNotAnArray = page().apply { setItem(COSName.KIDS, COSInteger.ONE) }
        val anomalies = mapOf(
            "un enfant entier" to counted(2, page(), COSInteger.ONE, page()),
            "un enfant nul" to counted(2, page(), COSNull.NULL, page()),
            "une référence vers rien" to counted(2, page(), COSObject(null), page()),
            "une page dont /Kids n'est pas un tableau" to counted(2, page(), kidsNotAnArray),
            "une page atteinte deux fois" to counted(2, reference(shared), reference(shared)),
            "un nœud atteint deux fois" to counted(1, reference(sharedNode), reference(sharedNode)),
            "un /Count de la racine faux" to counted(THREE, page(), page()),
            "un /Count d'un nœud faux" to counted(2, page(), counted(2, page())),
            "un /Count absent" to node(page()),
            "un /Count qui n'est pas un entier" to node(page()).apply { setItem(COSName.COUNT, COSName.PAGE) },
            "une racine qui est sa propre page" to page(),
        )

        anomalies.forEach { (anomaly, root) ->
            assertWithMessage(anomaly).that(PageTree.of(catalog(root)) {}.regular).isFalse()
        }
        assertWithMessage("sans arbre").that(PageTree.of(COSDictionary()) {}.regular).isFalse()
    }

    /** Des pages en ligne, que la borne des objets ne compte pas : au `kPageMaxNum` de PDFium, le compte n'y vaut plus. */
    @Test
    fun `a tree that reaches the page limit of PDFium is irregular`() {
        val root = counted(PDFIUM_PAGE_LIMIT - 1, *Array(PDFIUM_PAGE_LIMIT - 1) { COSDictionary() })
        assertThat(PageTree.of(catalog(root)) {}.regular).isTrue()

        (root.getDictionaryObject(COSName.KIDS) as COSArray).add(COSDictionary())
        root.setInt(COSName.COUNT, PDFIUM_PAGE_LIMIT)
        assertThat(PageTree.of(catalog(root)) {}.regular).isFalse()
    }

    private fun page() = COSDictionary().apply { setItem(COSName.TYPE, COSName.PAGE) }

    private fun counted(count: Int, vararg kids: COSBase) = node(*kids).apply { setInt(COSName.COUNT, count) }

    private fun node(vararg kids: COSBase) = COSDictionary().apply {
        setItem(COSName.TYPE, COSName.PAGES)
        setItem(COSName.KIDS, COSArray().apply { kids.forEach { add(it) } })
    }

    private fun reference(target: COSBase) = COSObject(target)

    private fun catalog(root: COSDictionary) = COSDictionary().apply { setItem(COSName.PAGES, reference(root)) }

    private companion object {
        const val THREE = 3
        const val FOUR = 4
        const val DEPTH = 100_000
        const val BOUND = 100

        /** Le `kPageMaxNum` de PDFium. */
        const val PDFIUM_PAGE_LIMIT = 0xFFFFF

        /** Trois pages et un nœud. */
        const val CHILDREN = 4
    }
}
