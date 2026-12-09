package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.Password
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.PDEncryption
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.encryption.StandardSecurityHandler
import java.io.OutputStream

/**
 * Ce que le chiffrement d'un document ouvert permet d'en faire (docs/phase1/P6-enregistrement.md § PDF chiffré).
 *
 * Réécrire en entier un document chiffré, c'est le rechiffrer : PdfBox l'exige, et il faut alors les DEUX mots de
 * passe, pour que chacun ouvre la sortie comme il ouvrait l'entrée. Ouvert par le propriétaire, le mot de passe
 * utilisateur se retrouve en R2 à R4, où `/O` le contient chiffré ; en R5 et R6, `/O` et `/U` ne sont que des
 * empreintes, il n'est connu que s'il est vide ou égal à celui du propriétaire. Sinon, seul l'ajout incrémental
 * garde le document tel qu'il est protégé. Repris du prototype (`save/EncryptionFacts.kt`).
 *
 * Connaître les deux ne suffit pas toujours (D-057) : le rechiffrement en AES-256 doit les garder tels quels, ce que
 * PdfBox ne fait pas de tous ([Reencryption.of]). Un tel document ne se rechiffre pas, et s'enregistre donc par ajout.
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
    /** De quoi le rechiffrer à l'identique ; nul s'il ne se rechiffre pas. */
    val reencryption: Reencryption?,
) {
    init {
        require(userPassword == null || openedAsOwner) {
            "le mot de passe utilisateur ne se retrouve que par le propriétaire"
        }
        require(reencryption == null || reencryption.user == userPassword) {
            "un rechiffrement sans le mot de passe utilisateur retrouvé"
        }
    }

    /** Les droits de qui a ouvert le document. */
    val rights: Rights get() = if (openedAsOwner) Rights.ALL else userRights

    /** Le document peut être réécrit en entier, et rechiffré à l'identique. */
    val canReencrypt: Boolean get() = reencryption != null

    companion object {
        /**
         * Les faits du chiffrement de [document], ouvert avec [password] (le mot de passe vide s'il n'y en a pas) ;
         * nul s'il n'est pas chiffré. Seul le filtre standard arrive ici : l'ouverture refuse les autres.
         */
        fun read(document: PDDocument, password: Password?): EncryptionFacts? {
            val encryption = document.encryption ?: return null
            check(encryption.filter == StandardSecurityHandler.FILTER) { "chiffrement non standard ouvert" }
            val openedAsOwner = document.openedWithOwnerPassword
            val userRights = Rights.of(encryption.permissions, encryption.revision)
            // Ouvert par le propriétaire, le mot de passe qui l'a ouvert est le sien.
            val owner = Password(password?.text.orEmpty())
            val user = if (openedAsOwner) UserPassword(document, encryption).recover(owner.text)?.let(::Password) else null
            return EncryptionFacts(
                revision = encryption.revision,
                userRights = userRights,
                openedAsOwner = openedAsOwner,
                userPassword = user,
                reencryption = user?.let { Reencryption.of(owner, it, userRights) },
            )
        }
    }
}

/**
 * Ce qu'il faut pour rechiffrer un document réécrit à l'identique : ses deux mots de passe, et les droits de qui ouvre
 * avec celui de l'utilisateur. Le chiffrement neuf est toujours un AES-256 (R6).
 */
internal class Reencryption private constructor(val owner: Password, val user: Password, val userRights: Rights) {
    /**
     * La politique de PdfBox qui le rechiffre : les droits réécrits un à un ([Rights.toAccessPermission]), jamais
     * l'entier `/P` d'origine, dont le sens dépend de la révision.
     */
    fun policy(): StandardProtectionPolicy =
        StandardProtectionPolicy(owner.text, user.text, userRights.toAccessPermission()).apply {
            encryptionKeyLength = AES_256_BITS
        }

    companion object {
        private const val AES_256_BITS = 256

        /**
         * De quoi rechiffrer le document de mots de passe [owner] et [user], s'ils se gardent tels quels ; nul sinon.
         * Deux cas ne se gardent pas (bytecode de PdfBox-Android 2.0.27.0, `prepareDocumentForEncryption`) :
         * - un propriétaire vide, que PdfBox remplace par l'utilisateur : la sortie donnerait tous les droits à qui
         *   tape le mot de passe d'ouverture. Seul un document de R2 à R4 y arrive (en R5 et R6, l'utilisateur ne se
         *   retrouve alors que vide) ;
         * - un mot de passe que refuse le SASLprep des mots de passe enregistrés (RFC 4013), que PdfBox applique aux
         *   deux en R6 : un caractère de contrôle, admis en R2 à R4, un caractère d'usage privé, un caractère que
         *   l'Unicode de l'appareil ne définit pas (`Character.isDefined`), un mélange de sens d'écriture que RFC 3454
         *   interdit (de l'hébreu qui finit par des chiffres). PdfBox lève alors une `IllegalArgumentException`. Sa
         *   méthode n'étant pas publique, et son verdict dépendant de l'appareil, c'est PdfBox lui-même qui en juge,
         *   ici, en chiffrant un document vide avec la même politique.
         */
        fun of(owner: Password, user: Password, userRights: Rights): Reencryption? {
            if (owner.text.isEmpty() && user.text.isNotEmpty()) return null
            val reencryption = Reencryption(owner, user, userRights)
            return reencryption.takeIf { it.acceptedByPdfBox() }
        }
    }

    private fun acceptedByPdfBox(): Boolean = try {
        PDDocument().use { trial ->
            trial.protect(policy())
            trial.save(Discard)
        }
        true
    } catch (expected: IllegalArgumentException) {
        false
    }

    /** Un flux qui ne garde rien : seul compte que PdfBox accepte d'écrire. */
    private object Discard : OutputStream() {
        override fun write(b: Int) = Unit

        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }
}

/**
 * Ce document chiffré a été ouvert avec le mot de passe propriétaire. PdfBox ne le dit pas en clair : son
 * `isOwnerPermission` ne veut dire que « tous les droits accordés », ce qu'a aussi l'utilisateur d'un `/P` qui accorde
 * tout (`limites/chiffre-proprietaire-vide`, ouvert par l'utilisateur). Ce qui distingue les deux ouvertures (bytecode
 * de PdfBox-Android 2.0.27.0, `StandardSecurityHandler.prepareForDecryption`) : le propriétaire reçoit
 * `AccessPermission.getOwnerAccessPermission()`, l'utilisateur des droits lus de `/P`, puis figés par `setReadOnly()` ;
 * le document garde cet objet même (`COSParser.getAccessPermission`).
 */
internal val PDDocument.openedWithOwnerPassword: Boolean get() = !currentAccessPermission.isReadOnly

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
