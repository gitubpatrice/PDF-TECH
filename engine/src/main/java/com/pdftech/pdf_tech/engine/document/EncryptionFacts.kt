package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.Password
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.PDEncryption
import com.tom_roush.pdfbox.pdmodel.encryption.StandardSecurityHandler

/**
 * Ce que le chiffrement d'un document ouvert permet d'en faire (docs/phase1/P6-enregistrement.md § PDF chiffré).
 *
 * Réécrire en entier un document chiffré, c'est le rechiffrer : PdfBox l'exige, et il faut alors les DEUX mots de
 * passe, pour que chacun ouvre la sortie comme il ouvrait l'entrée. Ouvert par le propriétaire, le mot de passe
 * utilisateur se retrouve en R2 à R4, où `/O` le contient chiffré ; en R5 et R6, `/O` et `/U` ne sont que des
 * empreintes, il n'est connu que s'il est vide ou égal à celui du propriétaire. Sinon, seul l'ajout incrémental
 * garde le document tel qu'il est protégé. Repris du prototype (`save/EncryptionFacts.kt`).
 */
internal class EncryptionFacts(
    /** `/R` du dictionnaire de chiffrement. */
    val revision: Int,
    /** Les droits de qui ouvre avec le mot de passe utilisateur, lus selon [revision]. */
    val userRights: Rights,
    /** Ouvert avec le mot de passe propriétaire : tous les droits. */
    val openedAsOwner: Boolean,
    /** Le mot de passe utilisateur, s'il est connu (ouvert par le propriétaire seulement) ; nul sinon. */
    val userPassword: Password?,
) {
    init {
        require(userPassword == null || openedAsOwner) {
            "le mot de passe utilisateur ne se retrouve que par le propriétaire"
        }
    }

    /** Les droits de qui a ouvert le document. */
    val rights: Rights get() = if (openedAsOwner) Rights.ALL else userRights

    /** Les deux mots de passe sont connus : le document peut être réécrit en entier et rechiffré à l'identique. */
    val canReencrypt: Boolean get() = userPassword != null

    companion object {
        /**
         * Les faits du chiffrement de [document], ouvert avec [password] (le mot de passe vide s'il n'y en a pas) ;
         * nul s'il n'est pas chiffré. Seul le filtre standard arrive ici : l'ouverture refuse les autres.
         */
        fun read(document: PDDocument, password: Password?): EncryptionFacts? {
            val encryption = document.encryption ?: return null
            check(encryption.filter == StandardSecurityHandler.FILTER) { "chiffrement non standard ouvert" }
            val openedAsOwner = document.currentAccessPermission.isOwnerPermission
            return EncryptionFacts(
                revision = encryption.revision,
                userRights = Rights.of(encryption.permissions, encryption.revision),
                openedAsOwner = openedAsOwner,
                userPassword = if (openedAsOwner) {
                    UserPassword(document, encryption).recover(password?.text.orEmpty())?.let(::Password)
                } else {
                    null
                },
            )
        }
    }
}

/** Retrouve le mot de passe utilisateur d'un document ouvert par le propriétaire, par les calculs publics de PdfBox. */
private class UserPassword(document: PDDocument, private val encryption: PDEncryption) {
    private val handler = StandardSecurityHandler()
    private val revision = encryption.revision
    private val keyBytes = encryption.length / BITS_PER_BYTE
    private val documentId: ByteArray =
        (document.document.documentID?.getObject(0) as? COSString)?.bytes ?: ByteArray(0)

    /** Le mot de passe utilisateur, vérifié par PdfBox ; nul s'il ne peut être retrouvé. */
    fun recover(ownerPassword: String): String? {
        val candidates = listOfNotNull(decryptedFromOwnerKey(ownerPassword), "", ownerPassword)
        return candidates.firstOrNull { candidate ->
            handler.isUserPassword(
                candidate,
                encryption.userKey,
                encryption.ownerKey,
                encryption.permissions,
                documentId,
                revision,
                keyBytes,
                encryption.isEncryptMetaData,
            )
        }
    }

    /**
     * R2 à R4 : `/O` est le mot de passe utilisateur complété par le remplissage normalisé, chiffré en RC4 d'une clé
     * tirée du mot de passe propriétaire (ISO 32000-1, algorithme 7) ; déchiffré, puis débarrassé du remplissage.
     * Ces révisions écrivent les mots de passe en ISO 8859-1, comme PdfBox les lit.
     */
    private fun decryptedFromOwnerKey(ownerPassword: String): String? {
        if (revision > LAST_RC4_REVISION) return null
        val owner = ownerPassword.toByteArray(Charsets.ISO_8859_1)
        val padded = handler.getUserPassword(owner, encryption.ownerKey, revision, keyBytes)
        return String(withoutPadding(padded), Charsets.ISO_8859_1)
    }

    private companion object {
        const val BITS_PER_BYTE = 8
        const val LAST_RC4_REVISION = 4

        /** Le remplissage des mots de passe de R2 à R4 (ISO 32000-1 §7.6.3.3, algorithme 2, étape a). */
        val PADDING = intArrayOf(
            0x28, 0xBF, 0x4E, 0x5E, 0x4E, 0x75, 0x8A, 0x41, 0x64, 0x00, 0x4E, 0x56, 0xFF, 0xFA, 0x01, 0x08,
            0x2E, 0x2E, 0x00, 0xB6, 0xD0, 0x68, 0x3E, 0x80, 0x2F, 0x0C, 0xA9, 0xFE, 0x64, 0x53, 0x69, 0x7A,
        ).map(Int::toByte).toByteArray()

        /** Le plus court début de [padded] dont la suite est le début du remplissage. */
        fun withoutPadding(padded: ByteArray): ByteArray {
            val length = padded.indices.firstOrNull { start ->
                (start until padded.size).all { padded[it] == PADDING[it - start] }
            } ?: padded.size
            return padded.copyOf(length)
        }
    }
}
