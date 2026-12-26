package com.pdftech.pdf_tech.engine.pages

import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.document.DisplayedRotation
import com.pdftech.pdf_tech.engine.document.PageTree
import com.pdftech.pdf_tech.engine.job.DocumentTool
import com.pdftech.pdf_tech.engine.job.ModifyScope
import com.pdftech.pdf_tech.engine.write.Revision
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument

/**
 * Pivoter (D-060, décision 6) : chaque page distincte du document ([PageTree.pages]) tourne de [rotation], ajoutée à
 * celle que PdfRenderer lui affiche ([DisplayedRotation]). Une page désignée deux fois ne tourne qu'une fois.
 *
 * La page reçoit `floorMod(affichée + demandée, 360)`, un entier, sur son propre dictionnaire ; rien d'autre ne change,
 * ni ses parents, ni `/Info`, ni XMP (D-057 point 11). Toutes les rotations sont lues avant d'en écrire une : dans un
 * arbre où le `/Parent` d'une page mène à une autre page, chacune garde la rotation qu'elle affichait.
 */
internal class Rotate(private val rotation: Rotation) : DocumentTool {

    /** Un `checkpoint` par page lue, puis un `checkpoint` et un `progress` par page tournée. */
    override fun modify(document: PDDocument, scope: ModifyScope) {
        val pages = pagesOf(document, scope::checkpoint)
        val displayed = DisplayedRotation(document.document)
        val turned = pages.map { page ->
            scope.checkpoint()
            Math.floorMod(displayed.of(page) + rotation.degrees, FULL_TURN)
        }
        pages.forEachIndexed { index, page ->
            scope.checkpoint()
            page.setInt(COSName.ROTATE, turned[index])
            scope.progress(index + 1, pages.size)
        }
    }

    /** Les pages distinctes, chacune récrite en entier, et ce que `/Rotate` y ajoute (D-060, décision 7). */
    override fun revision(document: PDDocument, checkpoint: () -> Unit): Revision {
        val pages = pagesOf(document, checkpoint)
        return Revision(pages, ROTATE_BYTES * pages.size)
    }

    private fun pagesOf(document: PDDocument, checkpoint: () -> Unit): List<COSDictionary> =
        PageTree.of(document.documentCatalog.cosObject, checkpoint).pages

    private companion object {
        const val FULL_TURN = 360

        /** `/Rotate 270`, ses séparateurs et une marge : ce qu'une page peut gagner d'octets, entrée posée ou changée. */
        const val ROTATE_BYTES = 32L
    }
}
