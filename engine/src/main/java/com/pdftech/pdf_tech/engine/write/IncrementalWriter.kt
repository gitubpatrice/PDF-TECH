package com.pdftech.pdf_tech.engine.write

import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObjectKey
import com.tom_roush.pdfbox.io.RandomAccessRead
import com.tom_roush.pdfbox.pdfwriter.COSWriter
import com.tom_roush.pdfbox.pdfwriter.COSWriterXRefEntry
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.FilterOutputStream
import java.io.OutputStream

/**
 * L'ajout incrémental de PdfBox (ce que fait `PDDocument.saveIncremental`), deux défauts de PdfBox-Android 2.0.27
 * corrigés (`COSWriter`, relu par `javap`, tous deux vus sur l'appareil par `qpdf --check`) ; rien d'autre ne change.
 * L'ajout garde le format de la table de l'entrée, classique ou en flux, comme le font les signataires.
 *
 * - **`/Size` d'un trailer classique.** PdfBox (`doWriteTrailer`) lui donne le numéro de la dernière entrée de LA
 *   section écrite, plus un : juste pour un fichier écrit en entier, faux pour un ajout qui ne réécrit pas l'objet le
 *   plus haut. Vu : `/Size 16` dans un fichier dont les objets vont jusqu'à 26, où un lecteur strict ignorerait les
 *   objets 16 à 26 (la signature y est). Or `/Size` compte les objets de tout le fichier (ISO 32000-1 §7.5.5). Le
 *   nombre est corrigé quand PdfBox écrit le trailer : `number`, que PdfBox amorce au plus haut numéro du fichier puis
 *   augmente à chaque objet neuf, est le plus haut numéro de la sortie.
 * - **Table en flux sans entrée pour elle-même.** PdfBox (`doWriteXRefInc`) remplit la table en flux des objets écrits,
 *   sans le flux qui la porte (son `/Size`, `getNumber() + 2`, le compte pourtant). PdfBox n'écrit rien entre la fin
 *   du corps et ce flux, qui reçoit le numéro suivant : son entrée est déclarée là, à la position où il va être écrit.
 *   Seulement quand PdfBox n'écrit que la table en flux (`/XRefStm` absent : sinon il écrit aussi une table classique,
 *   qui reçoit déjà l'entrée du flux).
 *
 * Et une sortie qui n'a pas reçu la révision est un défaut (D-060, décision 2). Dès qu'un dictionnaire écrit porte
 * `/Type /Sig` ou `/DocTimeStamp`, `COSWriter` note où tombent `/Contents` et `/ByteRange` ; s'il a noté les deux,
 * `visitFromDocument` appelle `doWriteSignature` au lieu de `doWriteIncrement`, et `doWriteSignature`, sans
 * `SignatureInterface`, n'écrit rien. Cela n'arrive qu'à une révision qui récrit en ligne un dictionnaire de
 * signature, ce qu'aucun signataire ne produit.
 */
internal object IncrementalWriter {

    /**
     * Écrit dans [output] les octets de [original], d'où [document] a été chargé, puis la révision de [objects].
     * [original] est la source même que l'analyse a lue (la copie jugée, D-057) : jamais un fichier rouvert par son
     * chemin, qu'un autre aurait pu remplacer entre-temps. Elle reste à l'appelant, qui la ferme.
     *
     * @throws IllegalStateException PdfBox n'a pas écrit l'entrée suivie d'une révision : la sortie est incomplète.
     */
    fun write(document: PDDocument, original: RandomAccessRead, objects: Set<COSDictionary>, output: OutputStream) {
        val counted = CountedOutput(output)
        CorrectedWriter(counted, original, objects, document.document).use { it.write(document) }
        check(counted.count > original.length()) {
            "PdfBox n'a écrit que ${counted.count} octets pour une entrée de ${original.length()} : pas de révision"
        }
    }

    /** [output], dont on compte les octets écrits. */
    private class CountedOutput(output: OutputStream) : FilterOutputStream(output) {
        var count = 0L
            private set

        override fun write(byte: Int) {
            out.write(byte)
            count++
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            out.write(bytes, offset, length)
            count += length
        }
    }

    private class CorrectedWriter(
        output: OutputStream,
        source: RandomAccessRead,
        objects: Set<COSDictionary>,
        private val document: COSDocument,
    ) : COSWriter(output, source, objects) {

        override fun doWriteBody(doc: COSDocument) {
            super.doWriteBody(doc)
            if (doc.isXRefStream && doc.trailer.getLong(COSName.XREF_STM) == -1L) {
                addXRefEntry(COSWriterXRefEntry(standardOutput.pos, null, COSObjectKey(number + 1, 0)))
            }
        }

        override fun visitFromDictionary(obj: COSDictionary): Any? {
            if (obj === document.trailer) obj.setLong(COSName.SIZE, maxOf(obj.getLong(COSName.SIZE), number + 1))
            return super.visitFromDictionary(obj)
        }
    }
}
