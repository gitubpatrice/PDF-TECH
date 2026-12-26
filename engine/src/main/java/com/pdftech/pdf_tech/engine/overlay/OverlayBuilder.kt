package com.pdftech.pdf_tech.engine.overlay

import com.pdftech.pdf_tech.engine.document.DisplayedBox
import com.pdftech.pdf_tech.engine.document.DisplayedRotation
import com.pdftech.pdf_tech.engine.document.PageAttributes
import com.pdftech.pdf_tech.engine.document.identitySet
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.io.ScratchFile
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.documentinterchange.markedcontent.PDPropertyList
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import java.util.IdentityHashMap

/** Ce que donne la construction du calque d'une page ([OverlayBuilder]). */
internal sealed interface Overlay {
    /** Rien à dessiner par-dessus la page. */
    data object Nothing : Overlay

    /** Plus d'annotations que le rendu n'en supporte : la page se montre sans elles. */
    data object TooMany : Overlay

    /** Le calque : un document d'une page, qui renvoie aux objets de l'original. L'enregistrer avant de fermer celui-ci. */
    class Built(val document: PDDocument) : Overlay
}

/**
 * Le calque des annotations d'une page de [source] (D-028 ; D-062, D.4) : PdfRenderer n'en dessine aucune, sauf les champs de
 * formulaire à partir d'Android 15, que le calque lui laisse alors ([withFields] faux). C'est une page de même boîte et de même
 * rotation, qui ne fait que peindre, à sa place, l'apparence de chaque annotation montrée ([ShownAppearances]). Rendue dans la
 * même image, par-dessus la page, elle s'y compose : un surlignage en « produit » laisse le texte noir.
 *
 * Aucun objet de [source] n'est modifié : la session le lit encore. Une page qui a plus de [maxAnnotations] annotations à
 * dessiner n'a pas de calque.
 */
internal class OverlayBuilder(
    private val source: PDDocument,
    private val withFields: Boolean,
    private val maxAnnotations: Int,
) {
    private val attributes = PageAttributes(source.document)
    private val boxes = DisplayedBox(source.document)
    private val rotations = DisplayedRotation(source.document)

    /** Le calque de [page] ; [checkpoint] se lit à chaque annotation, et à chaque tampon de leur contenu. */
    fun build(page: COSDictionary, checkpoint: () -> Unit): Overlay {
        val shown = ShownAppearances.of(page, withFields, maxAnnotations, checkpoint)
        val box = boxes.of(page)
        return when {
            shown.isEmpty() || box == null -> Overlay.Nothing
            shown.size > maxAnnotations -> Overlay.TooMany
            else -> built(page, box, shown, checkpoint)
        }
    }

    private fun built(page: COSDictionary, box: PDRectangle, shown: List<ShownAppearance>, checkpoint: () -> Unit): Overlay {
        val overlay = PDDocument()
        var isDrawn = false
        try {
            compose(overlay, page, box, shown, checkpoint)
            isDrawn = true
        } finally {
            if (!isDrawn) overlay.close()
        }
        return Overlay.Built(overlay)
    }

    private fun compose(
        overlay: PDDocument,
        page: COSDictionary,
        box: PDRectangle,
        shown: List<ShownAppearance>,
        checkpoint: () -> Unit,
    ) {
        val layer = PDPage(box)
        layer.rotation = rotations.of(page)
        layer.resources = PDResources(fallbacks(page, shown, checkpoint))
        overlay.addPage(layer)
        // Sans cette configuration, PDFium montrerait tout contenu facultatif, même ce que l'auteur a masqué.
        source.documentCatalog.cosObject.getItem(COSName.OCPROPERTIES)
            ?.let { overlay.documentCatalog.cosObject.setItem(COSName.OCPROPERTIES, it) }
        draw(overlay, layer, shown, checkpoint)
    }

    /** Peint chaque apparence, à sa place ; celle que plusieurs annotations partagent n'est qu'une fois dans le calque. */
    private fun draw(overlay: PDDocument, layer: PDPage, shown: List<ShownAppearance>, checkpoint: () -> Unit) {
        val scratch = ScratchFile.getMainMemoryOnlyInstance()
        val forms = IdentityHashMap<COSStream, PDFormXObject>()
        val formOf = { source: COSStream ->
            PDFormXObject(OverlayForm(source, scratch)).also { layer.resources.put(COSName.getPDFName("$FORM${forms.size}"), it) }
        }
        PDPageContentStream(overlay, layer, PDPageContentStream.AppendMode.OVERWRITE, false).use { content ->
            shown.forEach { appearance ->
                checkpoint()
                val optional = appearance.optionalContent
                content.saveGraphicsState()
                if (optional != null) content.beginMarkedContent(COSName.OC, PDPropertyList.create(optional))
                content.transform(appearance.placement)
                content.drawForm(forms.getOrPut(appearance.form) { formOf(appearance.form) })
                if (optional != null) content.endMarkedContent()
                content.restoreGraphicsState()
            }
        }
    }

    /**
     * Ce que PDFium cherchera dans la page quand une apparence n'a pas la catégorie de ressources qu'elle emploie (point 6) : de
     * chaque catégorie, les seules entrées que nomment les apparences à qui elle manque. Sans ce choix, le calque d'une page
     * numérisée emporterait son image.
     */
    private fun fallbacks(page: COSDictionary, shown: List<ShownAppearance>, checkpoint: () -> Unit): COSDictionary {
        val offered = attributes.find(page, COSName.RESOURCES) as? COSDictionary ?: return COSDictionary()
        val categories = CATEGORIES.associateWith { offered.getDictionaryObject(it) as? COSDictionary ?: COSDictionary() }
        val known = categories.values.flatMapTo(HashSet()) { entries -> entries.keySet().map(COSName::getName) }
        val lent = COSDictionary()
        shown.mapTo(identitySet(), ShownAppearance::form).forEach { form ->
            val own = form.getDictionaryObject(COSName.RESOURCES) as? COSDictionary
            val missing = categories.filterKeys { own?.getDictionaryObject(it) !is COSDictionary }
            if (missing.isNotEmpty()) lent.lend(missing, ContentNames.of(form, known, checkpoint))
        }
        return lent
    }

    /** Ajoute à ces ressources les entrées de [categories] que nomme [names]. */
    private fun COSDictionary.lend(categories: Map<COSName, COSDictionary>, names: Set<String>) {
        categories.forEach { (category, entries) ->
            val named = entries.entrySet().filter { (name, _) -> name.name in names }
            if (named.isEmpty()) return@forEach
            val lent = getDictionaryObject(category) as? COSDictionary ?: COSDictionary().also { setItem(category, it) }
            named.forEach { (name, value) -> lent.setItem(name, value) }
        }
    }

    private companion object {
        /**
         * Le nom des apparences dans les ressources du calque. PdfBox les nommerait `Form1`, `Form2`… : une apparence sans
         * `/XObject`, qui citerait un de ces noms absent de sa page, dessinerait celle d'une autre annotation.
         */
        const val FORM = "PdfTechOverlay"

        val CATEGORIES = listOf(
            COSName.FONT,
            COSName.XOBJECT,
            COSName.EXT_G_STATE,
            COSName.COLORSPACE,
            COSName.PATTERN,
            COSName.SHADING,
            COSName.PROPERTIES,
        )
    }
}
