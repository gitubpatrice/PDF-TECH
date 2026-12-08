package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.Password
import com.tom_roush.pdfbox.pdmodel.PDDocument

/**
 * Les faits d'un document ouvert (R-15), lus une fois, à l'ouverture, et nulle part ailleurs : hors de `document`,
 * rien ne lit `/Perms`, les signatures, le chiffrement ni les droits. Chaque outil les reçoit avec le document, et sa
 * garde en tire ses refus (D-049).
 */
internal class DocumentFacts(
    val pages: Int,
    /** Nul : le document n'est pas chiffré. */
    val encryption: EncryptionFacts?,
    val signatures: SignatureFacts,
    /** La chaîne des références croisées tient ([StructureCheck]) ; sinon, PdfBox l'a réparée sans le dire. */
    val structureSound: Boolean,
) {
    companion object {
        /**
         * Les faits de [document], ouvert avec [password], dont les octets sont [bytes].
         *
         * @throws java.io.IOException une partie du document ne se lit pas.
         */
        fun read(document: PDDocument, password: Password?, bytes: ByteSource): DocumentFacts = DocumentFacts(
            pages = document.numberOfPages,
            encryption = EncryptionFacts.read(document, password),
            signatures = SignatureFacts.read(document),
            structureSound = StructureCheck.isSound(bytes),
        )
    }
}
