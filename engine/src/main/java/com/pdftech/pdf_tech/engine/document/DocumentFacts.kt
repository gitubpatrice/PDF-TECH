package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.Passwords
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.IOException

/**
 * Les faits d'un document ouvert (R-15), lus une fois, à l'ouverture, et nulle part ailleurs : hors de `document`,
 * rien ne lit `/Perms`, les signatures, le chiffrement ni les droits. Chaque outil les reçoit avec le document, et sa
 * garde en tire ses refus (D-049).
 */
internal class DocumentFacts(
    /** Les places de page de [PageTree] : ce que PdfRenderer affiche, jamais le `/Count` de l'arbre (D-060). */
    val pages: Int,
    /**
     * L'arbre des pages est régulier ([PageTree.regular]) : ses places sont les rangs de PdfRenderer, si elles sont
     * autant (D-062, B.4, point 8).
     */
    val pageTreeRegular: Boolean,
    /** Nul : le document n'est pas chiffré. */
    val encryption: EncryptionFacts?,
    val signatures: SignatureFacts,
    /** La chaîne des références croisées tient ([StructureCheck]) ; sinon, PdfBox l'a réparée sans le dire. */
    val structureSound: Boolean,
) {
    companion object {
        /**
         * Les faits de [document], ouvert avec [passwords], dont les octets sont [bytes] ; [checkpoint] à chaque page.
         *
         * @throws IOException une partie du document ne se lit pas, ou il nomme un chiffrement que l'ouverture n'a pas
         *   appliqué.
         */
        fun read(document: PDDocument, passwords: Passwords, bytes: ByteSource, checkpoint: () -> Unit): DocumentFacts {
            val chain = StructureCheck.chain(bytes)
            val encryption = EncryptionFacts.read(document, passwords)
            // Mesuré (corpus `limites/chiffre-xref-flux-tronque`, API 34) : la réparation de PdfBox ne reprend pas le
            // `/Encrypt` d'un flux de références croisées, et le document chiffré s'ouvrait comme en clair, quel que
            // soit le mot de passe. Une chaîne saine n'en protège pas : PdfBox reconstruit aussi celle dont un flux de
            // références ne se décode pas jusqu'au bout (`limites/chiffre-xref-flux-abime`, D-061, E4).
            if (encryption == null && StructureCheck.namesEncryption(bytes, chain)) {
                throw IOException("il nomme un chiffrement que l'ouverture n'a pas appliqué")
            }
            val tree = PageTree.of(document.documentCatalog.cosObject, checkpoint)
            return DocumentFacts(
                pages = tree.slots.size,
                pageTreeRegular = tree.regular,
                encryption = encryption,
                signatures = SignatureFacts.read(document),
                structureSound = chain.sound,
            )
        }
    }
}
