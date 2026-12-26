package com.pdftech.pdf_tech.engine.document

/** Un document écrit à la main ([HandWrittenPdf]) d'après le contenu de ses pages, pour les tests du texte. */
internal object ContentPdf {
    /** L'objet de la première page, celui de son contenu, et celui du formulaire que chaque page peut dessiner. */
    const val PAGE = 10
    const val CONTENT = 20
    const val FORM = 40

    /**
     * Un document dont chaque page porte l'un de [contents], dix au plus, sans `/Type` ; [more] s'ajoute à leur dictionnaire.
     * Une page peut dessiner le formulaire [FORM] sous le nom `/F0`.
     */
    fun document(vararg contents: String, more: String = ""): HandWrittenPdf {
        require(contents.size <= CONTENT - PAGE)
        val kids = contents.indices.joinToString(" ") { "${PAGE + it} 0 R" }
        val pdf = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
            .put(2, "<< /Type /Pages /Kids [$kids] /Count ${contents.size} /MediaBox [0 0 612 792] /Resources 3 0 R >>")
            .put(3, "<< /Font << /H 4 0 R >> /XObject << /F0 $FORM 0 R >> >>")
            .put(4, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
        contents.forEachIndexed { index, content ->
            pdf.put(PAGE + index, "<< /Parent 2 0 R /Contents ${CONTENT + index} 0 R $more >>")
            pdf.put(CONTENT + index, stream(content))
        }
        return pdf
    }

    fun form(content: String, resources: String = "/Font << /H 4 0 R >>", more: String = "") =
        stream(content, more = "/Type /XObject /Subtype /Form /BBox [0 0 612 792] /Resources << $resources >> $more")

    /** Un flux de [content], de dictionnaire [more]. */
    fun stream(content: String, more: String = "") = "<< /Length ${content.length} $more >>\nstream\n$content\nendstream"

    fun text(text: String, y: Int = 700) = "BT /H 12 Tf 50 $y Td ($text) Tj ET"
}
