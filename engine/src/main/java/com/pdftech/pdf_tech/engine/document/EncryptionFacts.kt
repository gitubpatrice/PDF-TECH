package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.Password
import com.tom_roush.pdfbox.cos.COSName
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
    private val keyBytes = keyBytesOf(encryption)

    /** Le premier identifiant du document, comme le lit PdfBox pour ouvrir ; vide s'il n'y en a pas. */
    private val documentId: ByteArray = document.document.documentID?.takeIf { it.size() > 0 }
        ?.let { it.getObject(0) as? COSString }?.bytes ?: ByteArray(0)

    /**
     * Le mot de passe utilisateur, vérifié par PdfBox ; nul s'il ne peut être retrouvé. En R5 et R6, il est comparé
     * tel quel, sans SASLprep (inaccessible dans PdfBox) : un mot de passe que SASLprep transformerait n'est pas
     * retrouvé, et le document ne se rechiffre pas. Un refus de trop, jamais un mot de passe faux.
     */
    fun recover(ownerPassword: String): String? {
        val candidates = (decryptedFromOwnerKey(ownerPassword) + listOf("", ownerPassword)).distinct()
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
     * tirée du mot de passe propriétaire (ISO 32000-1, algorithme 7) ; déchiffré, puis débarrassé du remplissage. Un
     * mot de passe de 32 octets n'en a pas, et sa fin peut ressembler au début du remplissage : le bloc entier est
     * aussi un candidat. Ces révisions écrivent les mots de passe en ISO 8859-1, comme PdfBox les lit.
     */
    private fun decryptedFromOwnerKey(ownerPassword: String): List<String> {
        if (revision > LAST_RC4_REVISION) return emptyList()
        val owner = ownerPassword.toByteArray(Charsets.ISO_8859_1)
        val padded = handler.getUserPassword(owner, encryption.ownerKey, revision, keyBytes)
        return listOf(withoutPasswordPadding(padded), padded).map { String(it, Charsets.ISO_8859_1) }
    }

    private companion object {
        const val LAST_RC4_REVISION = 4
    }
}

/**
 * La longueur de clé, en octets, que prend PdfBox pour ouvrir [encryption] (bytecode de PdfBox-Android 2.0.27.0,
 * `StandardSecurityHandler.prepareForDecryption`) : 5 en `/V 1` ; sinon `/Length`, 40 bits s'il manque ; en `/V 4`
 * ou 5, la méthode du filtre `/StdCF` l'emporte (AES-128 ou AES-256), sauf un `/Length` écrit plus court. Mesuré :
 * `/Length` seul ne suffit pas, un AES-128 sans `/Length` (`limites/chiffre-aesv2-sans-longueur`) ne rendait pas son
 * mot de passe utilisateur.
 */
private fun keyBytesOf(encryption: PDEncryption): Int {
    val declared = encryption.length / BITS_PER_BYTE
    val method = encryption.stdCryptFilterDictionary?.cryptFilterMethod
        ?.takeIf { encryption.version == CRYPT_FILTER_VERSION || encryption.version == AES_256_VERSION }
    val aes = when (method) {
        COSName.AESV2 -> AES_128_BYTES
        COSName.AESV3 -> AES_256_BYTES
        else -> null
    }
    return when {
        encryption.version == RC4_40_VERSION -> RC4_40_BYTES
        aes == null -> declared
        encryption.cosObject.containsKey(COSName.LENGTH) -> minOf(aes, declared)
        else -> aes
    }
}

/**
 * Le mot de passe que porte [padded], un bloc de R2 à R4 : son plus court début dont la suite est le début du
 * remplissage normalisé (ISO 32000-1 §7.6.3.3, algorithme 2, étape a) ; [padded] entier si aucun.
 */
internal fun withoutPasswordPadding(padded: ByteArray): ByteArray {
    val length = padded.indices.firstOrNull { start ->
        padded.size - start <= PASSWORD_PADDING.size &&
            (start until padded.size).all { padded[it] == PASSWORD_PADDING[it - start] }
    } ?: padded.size
    return padded.copyOf(length)
}

/** Les 32 octets du remplissage, tels que la norme les écrit. */
private val PASSWORD_PADDING = "28BF4E5E4E758A4164004E56FFFA01082E2E00B6D0683E802F0CA9FE6453697A".hexToByteArray()

private const val BITS_PER_BYTE = 8
private const val RC4_40_VERSION = 1
private const val CRYPT_FILTER_VERSION = 4
private const val AES_256_VERSION = 5
private const val RC4_40_BYTES = 5
private const val AES_128_BYTES = 16
private const val AES_256_BYTES = 32
