package com.pdftech.pdf_tech.engine.document

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File

/**
 * Les arbres de pages écrits à la main que lisent l'oracle de [PageTree] (`PageTreeOracleTest`) et la preuve de
 * l'identité des rangs (`SessionRanksTest` ; D-062, B.4, point 12). Chaque page d'un arbre [drawn] a sa largeur propre :
 * la largeur d'une page ouverte dit laquelle c'est.
 */
internal object PageTreeCases {
    /**
     * Les cas dont chaque page a sa largeur propre : ceux de l'oracle de [PageTree] (D-060, décision 5 ; D-061, E4, D9),
     * puis des arbres réguliers profonds.
     */
    val drawn: List<TreeCase> by lazy { FLAT + DEEP }

    /** [drawn], et chacun des irréguliers à pages toutes de même format : un rang croisé n'y change aucune taille. */
    val all: List<TreeCase> by lazy { drawn + drawn.filter { it.order == null }.map(TreeCase::inOneFormat) }

    /** La largeur de chaque page que PdfRenderer compte, rang par rang ; nulle s'il ne la charge pas. */
    fun displayedWidths(file: File): List<Int?> = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        .use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                (0 until renderer.pageCount).map { index -> loaded(renderer, index) { it.width } }
            }
        }

    /**
     * Ce que [read] lit de la page [index] de [renderer], si PdfRenderer la charge ; nul sinon. L'oracle des tests,
     * écrit sans le code du moteur, pour qu'un sabotage du moteur ne le suive pas (D-062, B.5.4.1) : une page qu'il ne
     * charge pas lève « cannot load page » jusqu'à l'API 34, et s'ouvre de taille nulle à partir de l'API 35.
     */
    fun <T> loaded(renderer: PdfRenderer, index: Int, read: (PdfRenderer.Page) -> T): T? = try {
        renderer.openPage(index).use { page -> if (page.width > 0 && page.height > 0) read(page) else null }
    } catch (expected: IllegalStateException) {
        null
    }

    /** La largeur de chaque place de [PageTree], dans son ordre : sa `/MediaBox`, la sienne ou celle d'un nœud. */
    fun slotWidths(file: File): List<Int> = PDDocument.load(file).use { document ->
        PageTree.of(document.documentCatalog.cosObject) {}.slots.map { PDPage(it).mediaBox.width.toInt() }
    }

    private const val WIDTH_3 = 200
    private const val WIDTH_5 = 220
    private const val WIDTH_6 = 240

    /** La racine elle-même, quand elle est une page : 210 de large. */
    private const val ROOT_BOX = "/MediaBox [0 0 210 300]"

    /** Le nœud 7, quand il est une page : 230 de large. */
    private const val NODE_BOX = "/MediaBox [0 0 230 300]"

    /**
     * Les cas de l'oracle de [PageTree] : la racine (objet 2) ; les pages 3, 5 et 6, de 200, 220 et 240 de large ; le
     * nœud 7. Seuls `sain` et `racine-kids-vide`, sans page, sont réguliers.
     */
    private val FLAT = listOf(
        flat("sain", "<< /Type /Pages /Kids [3 0 R 5 0 R] /Count 2 >>", order = listOf(WIDTH_3, WIDTH_5)),
        // D9 : une racine sans /Kids.
        flat("racine-sans-kids", "<< /Type /Pages /Count 1 $ROOT_BOX >>"),
        flat("racine-sans-kids-ni-count", "<< /Type /Pages $ROOT_BOX >>"),
        flat("racine-kids-vide", "<< /Type /Pages /Kids [] /Count 0 $ROOT_BOX >>", order = emptyList()),
        flat("racine-kids-pas-un-tableau", "<< /Type /Pages /Kids 3 0 R /Count 1 $ROOT_BOX >>"),
        flat("racine-kids-pas-un-tableau-sans-count", "<< /Type /Pages /Kids 3 0 R $ROOT_BOX >>"),
        // Un /Count qui ment.
        flat("count-trop-petit", "<< /Type /Pages /Kids [3 0 R 5 0 R 6 0 R] /Count 1 >>"),
        flat("count-trop-grand", "<< /Type /Pages /Kids [3 0 R] /Count 3 >>"),
        flat("count-absent", "<< /Type /Pages /Kids [3 0 R 5 0 R] >>"),
        flat("count-negatif", "<< /Type /Pages /Kids [3 0 R 5 0 R] /Count -1 >>"),
        // Sous la racine : un enfant qui n'est pas un dictionnaire, ou dont /Kids n'est pas un tableau.
        flat("enfant-entier", "<< /Type /Pages /Kids [3 0 R 9 5 0 R] >>"),
        flat("enfant-entier-count", "<< /Type /Pages /Kids [3 0 R 9 5 0 R] /Count 2 >>"),
        flat("enfant-null", "<< /Type /Pages /Kids [3 0 R null 5 0 R] >>"),
        flat("enfant-reference-vers-rien", "<< /Type /Pages /Kids [3 0 R 12 0 R 5 0 R] >>"),
        flat("enfant-kids-entier", "<< /Type /Pages /Kids [3 0 R 7 0 R 5 0 R] >>", "<< /Kids 8 $NODE_BOX >>"),
        flat("enfant-kids-entier-count", "<< /Type /Pages /Kids [3 0 R 7 0 R 5 0 R] >>", "<< /Kids 8 /Count 1 $NODE_BOX >>"),
        flat("enfant-kids-entier-racine-count", "<< /Type /Pages /Kids [3 0 R 7 0 R 5 0 R] /Count 3 >>", "<< /Kids 8 $NODE_BOX >>"),
        flat("enfant-kids-vide", "<< /Type /Pages /Kids [3 0 R 7 0 R 5 0 R] >>", "<< /Type /Pages /Kids [] $NODE_BOX >>"),
    )

    /**
     * Des arbres réguliers profonds : plusieurs niveaux, des nœuds d'un enfant, des nœuds vides, des `/MediaBox`
     * héritées d'un nœud, et un arbre équilibré de 27 pages.
     */
    private val DEEP = listOf(
        regular(
            "profond",
            Node(Node(Node(Page(100), Page(101)), Node(Page(102))), Node(Page(103), Node(Node(Page(104), Page(105)))), Page(106)),
        ),
        regular("noeuds-d-un-enfant-et-vides", Node(Node(Node(Node(Page(110)))), Node(), Page(111), Node(Node(), Page(112)))),
        regular(
            "boites-heritees",
            Node(Node(Page(), width = 120), Node(Page(), Page(121), width = 122), Page(123), Page(), width = 124),
        ),
        regular("equilibre", Node(*Array(BRANCHES) { i -> Node(*Array(BRANCHES) { j -> Node(*leaves(i, j)) }) })),
    )

    private const val BRANCHES = 3

    /** Les pages du nœud (i, j) de l'arbre équilibré : chacune sa largeur, de 130 à 156 dans l'ordre du document. */
    private fun leaves(i: Int, j: Int) = Array(BRANCHES) { k -> Page(130 + (i * BRANCHES + j) * BRANCHES + k) }

    private fun flat(name: String, root: String, node: String = "null", order: List<Int>? = null) =
        TreeCase(name, mapOf(ROOT to root, 3 to page(WIDTH_3), 5 to page(WIDTH_5), 6 to page(WIDTH_6), 7 to node), order)

    private fun page(width: Int) = "<< /Type /Page /Parent $ROOT 0 R /MediaBox [0 0 $width 300] >>"

    /**
     * L'arbre régulier [root] : chaque `/Count` exact, chaque `/Parent` juste. L'ordre de ses pages est celui que le
     * test écrit, en profondeur d'abord, chacune avec sa largeur ou celle qu'elle hérite.
     */
    private fun regular(name: String, root: Node): TreeCase {
        val objects = sortedMapOf<Int, String>()
        val order = mutableListOf<Int>()
        var next = ROOT + 1

        // Écrit [tree] en objet [number] et rend ses pages ; [inherited] : la largeur que lui donne un nœud au-dessus.
        fun write(tree: Tree, number: Int, parent: Int?, inherited: Int?): Int {
            val entries = parent?.let { " /Parent $it 0 R" }.orEmpty() + tree.width?.let { " /MediaBox [0 0 $it 300]" }.orEmpty()
            return when (tree) {
                is Page -> {
                    objects[number] = "<< /Type /Page$entries >>"
                    order += checkNotNull(tree.width ?: inherited) { "$name : une page sans largeur" }
                    1
                }
                is Node -> {
                    val kids = tree.kids.map { it to next++ }
                    val count = kids.sumOf { (kid, kidNumber) -> write(kid, kidNumber, number, tree.width ?: inherited) }
                    val references = kids.joinToString(" ") { (_, kidNumber) -> "$kidNumber 0 R" }
                    objects[number] = "<< /Type /Pages /Kids [$references] /Count $count$entries >>"
                    count
                }
            }
        }

        write(root, ROOT, parent = null, inherited = null)
        return TreeCase(name, objects, order)
    }

    /** Un arbre que le test écrit : un nœud ou une page, et la `/MediaBox` qu'il porte, s'il en porte une. */
    private sealed class Tree(val width: Int?)

    /** Une page de [width] de large ; sans largeur, elle hérite celle d'un nœud. */
    private class Page(width: Int? = null) : Tree(width)

    /** Un nœud et ses enfants, dans l'ordre ; [width] : la largeur qu'il donne à ses pages qui n'en ont pas. */
    private class Node(vararg val kids: Tree, width: Int? = null) : Tree(width)
}

/**
 * Le fichier d'un arbre de pages : ses objets par numéro, la racine de l'arbre étant l'objet [ROOT] ; et, si l'arbre est
 * régulier selon la règle de D-062 (B.4, point 8), les largeurs de ses pages dans l'ordre du document ([order]),
 * DÉCLARÉES par l'auteur du cas d'après cette règle, jamais tirées de [PageTree] ; nul s'il ne l'est pas.
 */
internal class TreeCase(val name: String, private val objects: Map<Int, String>, val order: List<Int>?) {
    fun write(folder: File): File = objects.entries
        .fold(HandWrittenPdf().put(1, "<< /Type /Catalog /Pages $ROOT 0 R >>")) { pdf, (number, body) -> pdf.put(number, body) }
        .write(File(folder, "$name.pdf"))

    /** Le même arbre, chaque `/MediaBox` à la même largeur ; seulement pour un irrégulier, dont l'ordre ne se dit pas. */
    fun inOneFormat(): TreeCase {
        check(order == null) { "$name : un arbre régulier garde ses largeurs" }
        return TreeCase("$name-meme-format", objects.mapValues { (_, body) -> body.replace(BOX, ONE_BOX) }, order = null)
    }

    override fun toString() = name

    private companion object {
        val BOX = Regex("""/MediaBox \[0 0 \d+ 300]""")
        const val ONE_BOX = "/MediaBox [0 0 200 300]"
    }
}

/** L'objet de la racine de l'arbre, sous le catalogue (objet 1). */
private const val ROOT = 2
