package com.pdftech.pdf_tech.engine.write

import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdfwriter.COSWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.FilterOutputStream
import java.io.OutputStream

/**
 * L'enregistrement complet de PdfBox (`PDDocument.save` : les polices à réduire réduites, puis tout le document écrit),
 * toujours avec une table de références classique. À employer pour tout document lu d'un fichier.
 *
 * PdfBox-Android 2.0.27 garde le format de la table de l'entrée : un document lu d'un fichier à table en flux (PDF
 * 1.5, le format de la plupart des PDF récents) est réécrit avec une table en flux, et celle-ci n'a pas d'entrée pour
 * le flux lui-même (`COSWriter.doWriteXRefInc`, relu par `javap`) ; `qpdf --check` le signale, vu sur l'appareil.
 * Une réécriture de PdfBox 2.0 ne range aucun objet dans un flux d'objets : la table classique les décrit tous, se lit
 * partout depuis PDF 1.0, et n'a pas ce défaut. Corriger la table en flux n'est pas possible ici : `PDDocument.save`
 * crée son propre `COSWriter`, et en passer par un autre sauterait la réduction des polices, dont la liste
 * (`getFontsToSubset`) n'est pas publique. Un flux de contenu la remplit dès qu'il prend une police à réduire
 * (`PDPageContentStream.setFont`).
 *
 * Le trailer que PdfBox tire d'une table en flux garde le dictionnaire entier du flux : ses entrées propres (ISO
 * 32000-1, tableaux 5 et 17) n'ont pas de sens dans un trailer classique et en sont retirées. `/Size` et `/Prev`
 * restent à PdfBox, qui les écrit lui-même.
 */
internal object FullWriter {

    private val STREAM_ENTRIES = listOf(
        COSName.TYPE, COSName.W, COSName.INDEX,
        COSName.LENGTH, COSName.FILTER, COSName.DECODE_PARMS, COSName.F, COSName.F_FILTER, COSName.F_DECODE_PARMS,
        COSName.DL,
    )

    /** Écrit [document] en entier dans [output], qu'il ferme ; [written] reçoit à chaque objet écrit leur nombre. */
    fun write(document: PDDocument, output: OutputStream, written: (Long) -> Unit) {
        val cos = document.document
        if (cos.isXRefStream) {
            cos.setIsXRefStream(false)
            STREAM_ENTRIES.forEach(cos.trailer::removeItem)
        }
        document.save(ObjectHeaders(output, written))
    }

    /**
     * [output], où se comptent les objets que `COSWriter` écrit (D-060, décision 8) : `doWriteObject` écrit l'en-tête
     * de chacun en passant le tableau constant `COSWriter.OBJ` à `COSStandardOutputStream`, qui le donne tel quel à
     * la sortie, sans tampon entre eux (relu par `javap`). Si une version de PdfBox cessait de le passer, l'écriture se
     * donnerait d'un coup à sa fin, jamais au-delà ; `FullWriterTest` garde le compte exact.
     */
    private class ObjectHeaders(output: OutputStream, private val written: (Long) -> Unit) : FilterOutputStream(output) {
        private var objects = 0L

        override fun write(byte: Int) = out.write(byte)

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            out.write(bytes, offset, length)
            if (bytes === COSWriter.OBJ) written(++objects)
        }
    }
}
