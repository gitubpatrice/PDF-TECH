package com.pdftech.pdf_tech.engine.pages

import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf.Table
import com.pdftech.pdf_tech.engine.job.RecordingScope
import com.pdftech.pdf_tech.engine.write.IncrementalWriter
import com.tom_roush.pdfbox.io.RandomAccessBufferedFileInputStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File

/**
 * La page des oracles de la rotation (D-060, décision 6 ; D-061, E4) : 200 × 300 points, marquée d'un carré noir de 50
 * points en haut à gauche ([MARK]). Le coin où PdfRenderer dessine la marque dit la rotation qu'il affiche : un quart de
 * tour, dans le sens des aiguilles d'une montre, la porte en haut à droite.
 */
internal object MarkedPage {
    /** Le carré noir, en haut à gauche de la page. */
    const val MARK = "0 g 0 250 50 50 re f"

    /** Le `/Parent` de la page, le nœud racine (objet 2). */
    const val PARENT = "/Parent 2 0 R"

    /**
     * Le fichier d'une page marquée, écrit sous [file] avec ses références en [table] : la page en clair, ou membre
     * d'un flux d'objets si [compressed]. Hybride et compressée, sa révision par une table classique ([revised])
     * échappe au PdfRenderer d'Android 11 à 15 ([HiddenRevisions]).
     */
    fun write(file: File, table: Table, compressed: Boolean): File {
        val page = "<< /Type /Page $PARENT /MediaBox [0 0 200 300] /Contents 4 0 R >>"
        val pdf = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
            .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
            .put(4, "<< /Length ${MARK.length} >>\nstream\n$MARK\nendstream")
        return (if (compressed) pdf.putStream(5, mapOf(3 to page)) else pdf.put(3, page)).write(file, table)
    }

    /**
     * [input] tourné d'un quart de tour par Pivoter, puis enregistré sous [output] par une révision ([IncrementalWriter],
     * le mode d'un document signé).
     */
    fun revised(input: File, output: File): File = output.also {
        PDDocument.load(input).use { document ->
            Rotate(Rotation.QUARTER).modify(document, RecordingScope())
            val pages = document.pages.mapTo(HashSet()) { it.cosObject }
            RandomAccessBufferedFileInputStream(input).use { source ->
                output.outputStream().use { IncrementalWriter.write(document, source, pages, it) {} }
            }
        }
    }
}
