package com.pdftech.pdf_tech.engine.write

import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSBoolean
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdfwriter.COSWriter
import java.io.OutputStream

/**
 * [leaf], une valeur qui n'est ni un conteneur, ni une référence, ni `null`, écrite dans [output] comme `COSWriter` de
 * PdfBox-Android 2.0.27 l'écrit : une chaîne par `COSWriter.writeString` (littérale ou hexadécimale, selon ses octets et
 * `forceHexForm`), un réel par le texte qu'il garde (`valueAsString`, pas sa valeur en `float`), le reste par
 * `writePDF`. La borne en compte les octets ([WrittenSize]) ; l'empreinte les lit ([ChangeTracker]), pour qui deux
 * valeurs qui s'écrivent pareil n'en font qu'une, et deux qui s'écrivent autrement en font deux.
 */
internal fun writeLeaf(leaf: COSBase, output: OutputStream) {
    when (leaf) {
        is COSString -> COSWriter.writeString(leaf, output)
        is COSName -> leaf.writePDF(output)
        is COSInteger -> leaf.writePDF(output)
        is COSFloat -> leaf.writePDF(output)
        is COSBoolean -> leaf.writePDF(output)
        else -> error("une valeur que PdfBox 2.0.27 ne produit pas : ${leaf.javaClass.name}")
    }
}
