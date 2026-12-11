package com.pdftech.pdf_tech.engine.write

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObjectKey
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.io.RandomAccessRead
import com.tom_roush.pdfbox.pdfwriter.COSWriter
import com.tom_roush.pdfbox.pdfwriter.COSWriterXRefEntry
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.FilterOutputStream
import java.io.OutputStream

/**
 * L'ajout incrémental de PdfBox (ce que fait `PDDocument.saveIncremental`), trois défauts de PdfBox-Android 2.0.27
 * corrigés (`COSWriter`, relu par `javap` ; les deux premiers vus sur l'appareil par `qpdf --check`) ; rien d'autre ne
 * change. L'ajout garde le format de la table de l'entrée, classique ou en flux, comme le font les signataires.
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
 * - **`/ID` d'une révision** (D-060, relecture de la décision 7). PdfBox (`write`, 176 à 434) garde le premier élément
 *   de `/ID` et remplace le second par une empreinte neuve ; mais il prend ce premier élément sans le résoudre et le
 *   convertit en chaîne, ce qu'une référence fait échouer (`ClassCastException`) ; et un `/ID` qui n'a pas deux
 *   éléments, il le remplace en entier. Or ce premier élément entre dans la clé d'un document chiffré
 *   (`StandardSecurityHandler.getDocumentIDBytes`, qui le résout ; des octets vides sans lui) : changé, il rend
 *   illisible tout ce que la révision ne récrit pas. Le trailer reçoit donc, avant l'écriture, un `/ID` direct de
 *   deux éléments, dont le premier est celui que le déchiffrement a lu ([permanentId]) ; un document en clair qui n'en
 *   a pas perd son `/ID`, et PdfBox en écrit un neuf. La borne mesure le `/ID` ainsi écrit ([revisionId]).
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
     * chemin, qu'un autre aurait pu remplacer entre-temps. Elle reste à l'appelant, qui la ferme. [written] reçoit les
     * octets écrits à chaque écriture (D-060, décision 8).
     *
     * @throws IllegalStateException PdfBox n'a pas écrit l'entrée suivie d'une révision : la sortie est incomplète.
     */
    fun write(
        document: PDDocument,
        original: RandomAccessRead,
        objects: Set<COSDictionary>,
        output: OutputStream,
        written: (Long) -> Unit,
    ) {
        val trailer = document.document.trailer
        val first = permanentId(document.document)
        // Le second élément, PdfBox le remplace par une empreinte neuve.
        if (first == null) trailer.removeItem(COSName.ID) else trailer.setItem(COSName.ID, pair(first, first))
        val counted = CountedOutput(output, written)
        CorrectedWriter(counted, original, objects, document.document).use { it.write(document) }
        check(counted.count > original.length()) {
            "PdfBox n'a écrit que ${counted.count} octets pour une entrée de ${original.length()} : pas de révision"
        }
    }

    /**
     * Le `/ID` qu'écrit une révision de [document] : son identifiant permanent ([permanentId]), ou à défaut l'empreinte
     * que PdfBox en fait ; puis l'empreinte neuve que PdfBox y ajoute. Les empreintes, des MD5, sont ici seize octets
     * nuls : la borne mesure ce tableau comme il sera écrit ([WrittenSize.ofRevision]).
     */
    fun revisionId(document: COSDocument): COSArray {
        val fresh = COSString(ByteArray(MD5_BYTES))
        return pair(permanentId(document) ?: fresh, fresh)
    }

    /**
     * Le premier élément de `/ID` que garde une révision de [document] : celui que le déchiffrement a lu
     * (`getDocumentIDBytes` : `/ID` résolu, son premier élément résolu) ; une chaîne vide pour un document chiffré qui
     * n'en a pas, comme les octets qui ont fait sa clé ; nul pour un document en clair qui n'en a pas. L'analyse ne
     * charge que ce qu'atteignent `/Root`, `/Info` et les entrées du trailer : une référence dans le tableau qui ne
     * désigne rien d'autre reste sans cible, et compte comme absente. Un document chiffré ne peut être dans ce cas : son
     * déchiffrement lit ce premier élément de même, et lève sur une cible nulle (`checkcast` puis `getBytes`) ; une
     * cible lue alors l'est encore ici.
     */
    private fun permanentId(document: COSDocument): COSString? {
        val id = document.trailer.getDictionaryObject(COSName.ID) as? COSArray
        val first = id?.takeIf { it.size() > 0 }?.getObject(0) as? COSString
        return first ?: COSString(ByteArray(0)).takeIf { document.isEncrypted }
    }

    private fun pair(first: COSString, second: COSString) = COSArray().apply {
        add(first)
        add(second)
    }

    /** Une empreinte MD5, le second élément que PdfBox donne à `/ID`. */
    private const val MD5_BYTES = 16

    /** [output], dont on compte les octets écrits ; [written] reçoit leur compte à chaque écriture. */
    private class CountedOutput(output: OutputStream, private val written: (Long) -> Unit) : FilterOutputStream(output) {
        var count = 0L
            private set

        override fun write(byte: Int) {
            out.write(byte)
            count++
            written(count)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            out.write(bytes, offset, length)
            count += length
            written(count)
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
