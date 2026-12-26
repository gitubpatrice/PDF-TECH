package com.pdftech.pdf_tech.engine.overlay

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.util.Matrix

/** L'apparence [form] d'une annotation montrée, peinte sous [placement], et le contenu facultatif de l'annotation. */
internal class ShownAppearance(val form: COSStream, val placement: Matrix, val optionalContent: COSDictionary?)

/**
 * Les annotations d'une page qu'un lecteur montre à l'écran, et ce qu'il en dessine (D-062, D.4, points 3 et 4), selon
 * PDFium (`CPDF_AnnotList::DisplayAnnots`, `GetAnnotAPInternal`), lu dans ses sources.
 *
 * - **L'ordre** : celui de `/Annots`, les champs de formulaire après toutes les autres.
 * - **Les tues** : cachées (`Hidden`), pas pour l'écran (`NoView`), et les fenêtres de note (`Popup`).
 * - **L'apparence** : `/AP /N`, un flux ; ou, d'un dictionnaire d'états, celui que nomme `/AS`, sinon la valeur `/V` du champ ou
 *   de son parent si c'est un état, sinon `Off`. Une annotation sans apparence ne se dessine pas (D-028).
 *
 * Lues dans les dictionnaires, et non par `PDPage.getAnnotations` : une annotation qui ne se lit pas y ferait échouer toutes
 * celles de la page ; ici, elle seule manque.
 */
internal object ShownAppearances {
    private const val HIDDEN = 1 shl 1
    private const val NO_VIEW = 1 shl 5
    private const val RECTANGLE_NUMBERS = 4

    private val WIDGET = COSName.WIDGET.name
    private const val POPUP = "Popup"
    private const val OFF = "Off"

    /**
     * Ce qui se dessine par-dessus [page], dans l'ordre ; sans les champs de formulaire, sauf [withFields]. La lecture s'arrête à
     * la première apparence au-delà de [most], qu'elle rend aussi : un `/Annots` de quelques kilooctets peut citer des millions de
     * fois la même. [checkpoint] se lit à chaque annotation.
     */
    fun of(page: COSDictionary, withFields: Boolean, most: Int, checkpoint: () -> Unit): List<ShownAppearance> {
        val annotations = page.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: return emptyList()
        val others = mutableListOf<ShownAppearance>()
        val fields = mutableListOf<ShownAppearance>()
        var index = 0
        while (index < annotations.size() && others.size + fields.size <= most) {
            checkpoint()
            val annotation = (annotations.getObject(index++) as? COSDictionary)?.takeIf { isShown(it, withFields) } ?: continue
            appearanceOf(annotation)?.let { (if (isField(annotation)) fields else others) += it }
        }
        return others + fields
    }

    private fun isShown(annotation: COSDictionary, withFields: Boolean): Boolean =
        annotation.getInt(COSName.F, 0) and (HIDDEN or NO_VIEW) == 0 &&
            annotation.getNameAsString(COSName.SUBTYPE) != POPUP && (withFields || !isField(annotation))

    private fun isField(annotation: COSDictionary): Boolean = annotation.getNameAsString(COSName.SUBTYPE) == WIDGET

    private fun appearanceOf(annotation: COSDictionary): ShownAppearance? {
        val form = normalAppearance(annotation) ?: return null
        val rect = rectangle(annotation, COSName.RECT)
        val box = rectangle(form, COSName.BBOX)
        val placement = if (rect == null || box == null) {
            null
        } else {
            AppearancePlacement.matrix(rect, box, Matrix.createMatrix(form.getDictionaryObject(COSName.MATRIX)))
        }
        return placement?.let { ShownAppearance(form, it, annotation.getDictionaryObject(COSName.OC) as? COSDictionary) }
    }

    private fun normalAppearance(annotation: COSDictionary): COSStream? {
        val normal = (annotation.getDictionaryObject(COSName.AP) as? COSDictionary)?.getDictionaryObject(COSName.N)
        return when (normal) {
            is COSStream -> normal
            is COSDictionary -> normal.getDictionaryObject(COSName.getPDFName(stateOf(annotation, normal))) as? COSStream
            else -> null
        }
    }

    /** L'état que montre [annotation], parmi [states]. */
    private fun stateOf(annotation: COSDictionary, states: COSDictionary): String {
        val value = { from: COSDictionary? -> from?.getNameAsString(COSName.V)?.ifEmpty { null } }
        return annotation.getNameAsString(COSName.AS)?.ifEmpty { null }
            ?: (value(annotation) ?: value(annotation.getDictionaryObject(COSName.PARENT) as? COSDictionary))
                ?.takeIf { states.containsKey(it) }
            ?: OFF
    }

    private fun rectangle(owner: COSDictionary, key: COSName): PDRectangle? =
        (owner.getDictionaryObject(key) as? COSArray)?.takeIf { it.size() == RECTANGLE_NUMBERS }?.let(::PDRectangle)
}
