package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.document.ContentPdf
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import java.io.File

/**
 * Un document annoté, pour les tests du calque dans la session (D-062, D.4.3), et son jumeau ([twin]) : là où l'un a pour
 * annotation un carré rouge, l'autre le peint dans sa page. Calque dessiné, les deux ont la même image.
 */
internal object AnnotatedPages {
    /** Un carré rouge, en annotation. */
    const val SQUARE = 0

    /** Aucune annotation. */
    const val BARE = 1

    /** Une annotation de plus que le plafond de la production. */
    const val CROWDED = 2

    /** Le même carré que [SQUARE], sur une page tournée d'un quart de tour. */
    const val TURNED = 3

    /** Un champ de formulaire, que PdfRenderer dessine lui-même à partir de l'API 35. */
    const val FIELD = 4

    private const val PAGES = 5
    private const val FORM = 60
    private const val BOX = "100 600 200 700"
    private const val RED = "1 0 0 rg"

    /** Écrit le document dans [file]. */
    fun write(file: File): File = annotated().write(file)

    /** Le document, à compléter ou à changer. */
    fun annotated(): HandWrittenPdf {
        val many = Tools.ofThisProcess().sessionLimits.overlay.annotations + 1
        return ContentPdf.document(*Array(PAGES) { "" })
            .page(SQUARE, annots(annotation("Square")))
            .page(CROWDED, annots(annotation("Square").repeat(many)))
            .page(TURNED, annots(annotation("Square")) + "/Rotate 90")
            .page(FIELD, annots(annotation("Widget", "/FT /Btn /Ff 65536 /T (b)")))
            .put(FORM, ContentPdf.stream("$RED 0 0 100 100 re f", "/Type /XObject /Subtype /Form /BBox [0 0 100 100]"))
    }

    /** Écrit dans [file] le jumeau de [SQUARE] et de [TURNED], leur carré peint par la page. */
    fun twin(file: File): File =
        ContentPdf.document(*Array(PAGES) { "$RED 100 600 100 100 re f" }).page(TURNED, "/Rotate 90").write(file)

    /** L'objet de l'apparence que toutes les annotations partagent, de contenu [content] et de dictionnaire [more]. */
    fun HandWrittenPdf.withAppearance(content: String, more: String = ""): HandWrittenPdf =
        put(FORM, ContentPdf.stream(content, "/Type /XObject /Subtype /Form /BBox [0 0 100 100] $more"))

    private fun annots(annotations: String) = "/Annots [$annotations]"

    private fun annotation(kind: String, more: String = "") =
        "<< /Type /Annot /Subtype /$kind /F 4 /Rect [$BOX] /AP << /N $FORM 0 R >> $more >> "

    private fun HandWrittenPdf.page(index: Int, more: String) =
        put(ContentPdf.PAGE + index, "<< /Parent 2 0 R /Contents ${ContentPdf.CONTENT + index} 0 R $more >>")
}
