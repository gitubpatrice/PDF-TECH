package com.pdftech.pdf_tech.engine.pages

import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf.Table
import java.io.File

/**
 * Le document des clés une à une (`RevisionKeysTest` ; D-062, B.5.4.2) : un hybride à la manière de Word, une page de
 * 200 × 300 points qui hérite de son nœud sa `/MediaBox` et ses ressources. Son contenu dessine une marque noire en haut
 * à gauche sous l'état graphique `/GS1`, opaque, et une autre en bas à droite dans le contenu optionnel `/oc1`, allumé.
 * Les dictionnaires sont membres du flux d'objets 5 ; les flux, que nul flux d'objets ne porte, sont en clair. S'y
 * ajoutent les objets que désignent les valeurs des cas : des ressources et un état graphique plus clairs, un second
 * arbre de pages, une annotation qui couvre la page, une vignette, des métadonnées.
 */
internal object KeysDocument {
    const val CATALOG = 1
    const val NODE = 2
    const val PAGE = 3
    const val RESOURCES = 6
    const val GRAPHICS_STATE = 7

    /** Les dictionnaires du document, clé par clé (sans barre), dans le flux d'objets. */
    private val dictionaries: Map<Int, Map<String, String>> = mapOf(
        CATALOG to mapOf("Type" to "/Catalog", "Pages" to "2 0 R", "OCProperties" to "<< /OCGs [12 0 R] /D << /ON [12 0 R] >> >>"),
        NODE to mapOf("Type" to "/Pages", "Kids" to "[3 0 R]", "Count" to "1", "MediaBox" to BOX, "Resources" to "6 0 R"),
        PAGE to mapOf("Type" to "/Page", "Parent" to "2 0 R", "Contents" to "4 0 R"),
        RESOURCES to mapOf("ExtGState" to "<< /GS1 7 0 R >>", "Properties" to "<< /oc1 12 0 R >>"),
        GRAPHICS_STATE to mapOf("Type" to "/ExtGState", "ca" to "1"),
        // L'annotation dont l'apparence noircit toute la page, si elle se dessinait.
        9 to mapOf("Type" to "/Annot", "Subtype" to "/Square", "Rect" to BOX, "F" to "4", "AP" to "<< /N 10 0 R >>"),
        12 to mapOf("Type" to "/OCG", "Name" to "(calque)"),
        13 to mapOf("ExtGState" to "<< /GS1 14 0 R >>", "Properties" to "<< /oc1 12 0 R >>"),
        14 to mapOf("Type" to "/ExtGState", "ca" to "0.3"),
        15 to mapOf("Type" to "/Pages", "Kids" to "[16 0 R]", "Count" to "1", "MediaBox" to BOX, "Resources" to "6 0 R"),
        16 to mapOf("Type" to "/Page", "Parent" to "15 0 R", "Contents" to "8 0 R"),
    )

    /** Les flux, en clair : le contenu, un autre contenu, l'apparence de l'annotation, la vignette, les métadonnées. */
    private val streams: Map<Int, String> = mapOf(
        4 to stream("", "/GS1 gs 0 g 0 250 50 50 re f /OC /oc1 BDC 0 g 150 0 50 50 re f EMC"),
        8 to stream("", "0 g 150 250 50 50 re f"),
        10 to stream("/Type /XObject /Subtype /Form /BBox $BOX", "0 g 0 0 200 300 re f"),
        11 to stream("/Width 1 /Height 1 /ColorSpace /DeviceGray /BitsPerComponent 8", "0"),
        17 to stream("/Type /Metadata /Subtype /XML", "<x:xmpmeta xmlns:x='adobe:ns:meta/'/>"),
    )

    /** Écrit le document sous [file]. */
    fun write(file: File): File = HandWrittenPdf()
        .apply { streams.forEach { (number, body) -> put(number, body) } }
        .putStream(5, dictionaries.mapValues { (_, entries) -> dictionary(entries) })
        .write(file, Table.HYBRID)

    /** La valeur de chaque clé neutre d'une page ou d'un nœud : une valeur qui changerait l'image si PDFium la suivait. */
    val PAGE_NEUTRAL: Map<String, String> = mapOf(
        "Annots" to "[9 0 R]",
        "StructParents" to "0",
        "Tabs" to "/S",
        "Metadata" to "17 0 R",
        "PieceInfo" to "<< /PdfTech << /LastModified (D:20261220) /Private (x) >> >>",
        "LastModified" to "(D:20261220)",
        "AA" to "<< /O << /S /Named /N /NextPage >> >>",
        "B" to "[]",
        "Thumb" to "11 0 R",
        "Trans" to "<< /S /Wipe /D 1 >>",
        "Dur" to "5",
        "ID" to "(pdftech)",
        "PZ" to "2",
        "SeparationInfo" to "<< /Pages [3 0 R] /DeviceColorant /Black >>",
        "VP" to "[<< /Type /Viewport /BBox [0 0 100 100] >>]",
        "TrimBox" to SMALL_BOX,
        "BleedBox" to SMALL_BOX,
        "ArtBox" to SMALL_BOX,
        "BoxColorInfo" to "<< /TrimBox << /C [1 0 0] /W 10 >> >>",
        "AF" to "[]",
    )

    /** La valeur de chaque clé neutre du catalogue. */
    val CATALOG_NEUTRAL: Map<String, String> = mapOf(
        "AcroForm" to "<< /Fields [] /NeedAppearances true >>",
        "Perms" to "<< >>",
        "Names" to "<< /Dests << /Names [] >> >>",
        "Dests" to "<< /a [3 0 R /Fit] >>",
        "Outlines" to "<< /Type /Outlines /Count 0 >>",
        "Threads" to "[]",
        "OpenAction" to "[3 0 R /FitR 0 0 50 50]",
        "AA" to "<< /WC << /S /Named /N /NextPage >> >>",
        "URI" to "<< /Base (https://example.org/) >>",
        "Metadata" to "17 0 R",
        "StructTreeRoot" to "<< /Type /StructTreeRoot >>",
        "MarkInfo" to "<< /Marked true >>",
        "Lang" to "(fr-FR)",
        "SpiderInfo" to "<< /V 1.0 >>",
        "OutputIntents" to "[<< /Type /OutputIntent /S /GTS_PDFX /OutputConditionIdentifier (x) >>]",
        "PieceInfo" to "<< /PdfTech << /LastModified (D:20261220) /Private (x) >> >>",
        "Legal" to "<< >>",
        "Requirements" to "[]",
        "Collection" to "<< /Type /Collection >>",
        "ViewerPreferences" to "<< /HideToolbar true >>",
        "PageLayout" to "/TwoColumnLeft",
        "PageMode" to "/FullScreen",
        "PageLabels" to "<< /Nums [0 << /S /r >>] >>",
        "DSS" to "<< >>",
        "Extensions" to "<< /ADBE << /BaseVersion /1.7 /ExtensionLevel 3 >> >>",
        "Version" to "/2.0",
        "AF" to "[]",
    )

    /** Chaque clé neutre changée seule, sur la page, sur le nœud et sur le catalogue. */
    fun neutralCases(): List<KeyCase> =
        PAGE_NEUTRAL.map { (key, value) -> KeyCase("page-$key", PAGE, mapOf(key to value), drawn = false) } +
            PAGE_NEUTRAL.map { (key, value) -> KeyCase("noeud-$key", NODE, mapOf(key to value), drawn = false) } +
            CATALOG_NEUTRAL.map { (key, value) -> KeyCase("catalogue-$key", CATALOG, mapOf(key to value), drawn = false) }

    /**
     * Les clés de l'image et les objets d'un autre type : chacun change le dessin ([KeyCase.drawn]), sauf trois faux
     * positifs que la règle admet : `/Group` sur une page opaque, une clé qu'elle ne nomme pas, et `/UserUnit`, que le
     * PDFium d'Android 11 à 15 ne suit pas (mesuré sous les API 30, 34 et 35). `/OCProperties` change le dessin : PDFium
     * suit la configuration des calques. `/Kids` et `/Count` changent ensemble : un `/Count` seul faux fait inventer des
     * pages au PDFium de l'API 26 (B.5.4.1).
     */
    fun imageCases(): List<KeyCase> = listOf(
        KeyCase("page-Contents", PAGE, mapOf("Contents" to "8 0 R")),
        KeyCase("page-Resources", PAGE, mapOf("Resources" to "13 0 R")),
        KeyCase("page-MediaBox", PAGE, mapOf("MediaBox" to "[0 0 300 200]")),
        KeyCase("page-CropBox", PAGE, mapOf("CropBox" to "[0 0 100 100]")),
        KeyCase("page-Rotate", PAGE, mapOf("Rotate" to "90")),
        KeyCase("page-UserUnit", PAGE, mapOf("UserUnit" to "2"), drawn = false),
        KeyCase("page-Group", PAGE, mapOf("Group" to "<< /S /Transparency /CS /DeviceRGB >>"), drawn = false),
        KeyCase("page-inconnue", PAGE, mapOf("PdfTechInconnue" to "1"), drawn = false),
        KeyCase("noeud-Rotate", NODE, mapOf("Rotate" to "90")),
        KeyCase("noeud-MediaBox", NODE, mapOf("MediaBox" to "[0 0 300 200]")),
        KeyCase("noeud-Resources", NODE, mapOf("Resources" to "13 0 R")),
        KeyCase("noeud-Kids-Count", NODE, mapOf("Kids" to "[3 0 R 16 0 R]", "Count" to "2")),
        KeyCase("catalogue-Pages", CATALOG, mapOf("Pages" to "15 0 R")),
        KeyCase("catalogue-OCProperties", CATALOG, mapOf("OCProperties" to "<< /OCGs [12 0 R] /D << /OFF [12 0 R] >> >>")),
        KeyCase("etat-graphique", GRAPHICS_STATE, mapOf("ca" to "0.3")),
        KeyCase("ressources", RESOURCES, mapOf("ExtGState" to "<< /GS1 14 0 R >>")),
    )

    /** Le dictionnaire de [number] redéfini par [changes] : ses autres clés gardent leur valeur, leur ordre. */
    fun redefined(number: Int, changes: Map<String, String>): String = dictionary(dictionaries.getValue(number) + changes)

    private fun dictionary(entries: Map<String, String>) =
        entries.entries.joinToString(" ", "<< ", " >>") { (key, value) -> "/$key $value" }

    private fun stream(entries: String, content: String) = "<< $entries /Length ${content.length} >>\nstream\n$content\nendstream"

    private const val BOX = "[0 0 200 300]"
    private const val SMALL_BOX = "[0 0 50 50]"
}

/**
 * Un cas des clés une à une : l'objet [number] de [KeysDocument] redéfini par [changes]. [drawn] : la nouvelle valeur
 * change ce que PdfRenderer dessine, l'original se dessine donc autrement que la copie là où il cache la révision.
 */
internal class KeyCase(val name: String, val number: Int, val changes: Map<String, String>, val drawn: Boolean = true) {
    fun redefined(): Pair<Int, String> = number to KeysDocument.redefined(number, changes)
}
