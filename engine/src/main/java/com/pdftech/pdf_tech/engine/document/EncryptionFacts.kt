package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Passwords
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.PDEncryption
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.encryption.StandardSecurityHandler
import java.io.ByteArrayOutputStream
import java.text.Normalizer

/**
 * Ce que le chiffrement d'un document ouvert permet d'en faire (docs/phase1/P6-enregistrement.md § PDF chiffré).
 *
 * Réécrire en entier un document chiffré, c'est le rechiffrer : PdfBox l'exige, et il faut alors les DEUX mots de
 * passe, pour que chacun ouvre la sortie comme il ouvrait l'entrée. Ouvert par le propriétaire, le mot de passe
 * utilisateur se retrouve en R2 à R4, où `/O` contient ses 32 premiers octets chiffrés, s'il en fait au plus 30 ; en R5
 * et R6, `/O` et `/U` ne sont que des empreintes, il n'est connu que s'il est vide ou égal à celui du propriétaire
 * ([UserPassword]) ; la demande peut aussi le donner ([refusalOf]). Sinon,
 * seul l'ajout incrémental garde le document tel qu'il est protégé. Repris du prototype (`save/EncryptionFacts.kt`).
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
    /**
     * PdfBox écrit ce chiffrement comme il le lit (D-061, E4), ce qu'il ne fait pas de ses filtres à part. Dès la
     * version 4, il ne déchiffre pas ce que `/StmF` ou `/StrF` laisse en clair (`/Identity`, aussi quand il manque),
     * mais chiffre tout ce qu'il écrit : un ajout chiffrerait des chaînes que les lecteurs lisent en clair. Il ignore
     * `/EFF` : une réécriture chiffrerait une seconde fois des pièces jointes chiffrées par leur propre filtre
     * (bytecode de PdfBox-Android 2.0.27, `SecurityHandler` et `StandardSecurityHandler.prepareForDecryption`).
     */
    val writable: Boolean,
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

    /** Ses deux mots de passe sont connus, mais un rechiffrement ne les garderait pas tels quels ([Reencryption.of]). */
    val passwordsNotKept: Boolean get() = userPassword != null && reencryption == null

    companion object {
        /**
         * Pourquoi [user], donné à part pour mot de passe utilisateur de [document], ouvert, ne sert pas ; nul s'il sert,
         * ou si le document n'est pas chiffré (D-063, F5). Seule l'empreinte de l'utilisateur le prouve
         * ([UserPassword.opens]), jamais une ouverture, que le propriétaire réussit aussi : son mot de passe, tapé deux
         * fois, deviendrait celui de l'utilisateur, et les destinataires n'ouvriraient plus la sortie. Il se compare tel
         * quel, sans SASLprep : un refus de trop, jamais un mot de passe faux.
         */
        fun refusalOf(document: PDDocument, user: Password): Refusal? {
            val encryption = document.encryption ?: return null
            return when {
                !document.openedWithOwnerPassword -> Refusal.NotTheOwnerPassword
                !UserPassword(document.document, encryption).opens(user.text) -> Refusal.WrongUserPassword
                else -> null
            }
        }

        /**
         * Les faits du chiffrement de [document], ouvert avec [passwords] (le mot de passe vide s'il n'y en a pas), dont
         * celui de l'utilisateur, donné, est vérifié ([refusalOf]) ; nul s'il n'est pas chiffré. Seul le filtre standard
         * arrive ici : l'ouverture refuse les autres.
         */
        fun read(document: PDDocument, passwords: Passwords): EncryptionFacts? {
            val encryption = document.encryption ?: return null
            check(encryption.filter == StandardSecurityHandler.FILTER) { "chiffrement non standard ouvert" }
            val openedAsOwner = document.openedWithOwnerPassword
            val userRights = Rights.of(encryption.permissions, encryption.revision)
            // Ouvert par le propriétaire, le mot de passe qui l'a ouvert est le sien.
            val owner = Password(passwords.opening?.text.orEmpty())
            val user = if (openedAsOwner) {
                passwords.user ?: UserPassword(document.document, encryption).recover(owner.text)?.let(::Password)
            } else {
                null
            }
            return EncryptionFacts(
                revision = encryption.revision,
                userRights = userRights,
                openedAsOwner = openedAsOwner,
                userPassword = user,
                reencryption = user?.let { Reencryption.of(owner, it, userRights, encryption.revision) },
                writable = writable(encryption),
            )
        }

        /** Voir [EncryptionFacts.writable]. `/EFF` manquant vaut `/StmF` (ISO 32000-1 tableau 20). */
        private fun writable(encryption: PDEncryption): Boolean {
            if (encryption.version < FILTERED_VERSION) return true
            val streams = encryption.streamFilterName
            val attachments = encryption.cosObject.getDictionaryObject(EMBEDDED_FILES_FILTER) as? COSName ?: streams
            return streams != COSName.IDENTITY && encryption.stringFilterName != COSName.IDENTITY && attachments == streams
        }

        /** La version dès laquelle les filtres de chiffrement se nomment, et PdfBox les lit (`/V 4`). */
        private const val FILTERED_VERSION = 4
        private val EMBEDDED_FILES_FILTER = COSName.getPDFName("EFF")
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
         * De quoi rechiffrer le document de révision [revision], de mots de passe [owner] et [user], s'ils se gardent
         * tels quels ; nul sinon. Trois épreuves :
         * - en R2 à R4, un mot de passe est fait d'octets, que PdfBox lit en ISO 8859-1 et la norme en PDFDocEncoding
         *   (ISO 32000-1 §7.6.3.3, algorithme 2, étape a) ; en R6, de texte Unicode, que SASLprep prépare. Il ne passe
         *   de l'un à l'autre que s'il garde son sens ([movesToR6]) ;
         * - R2 à R4 ne lisent que [PADDED_BYTES] octets d'un mot de passe : au-delà, celui de l'utilisateur, donné à part,
         *   peut n'être que le début du vrai, ou finir autrement ; la sortie, qui les lit tous, refuserait le vrai ;
         * - PdfBox doit garder chacun pour ce qu'il est ([keptByPdfBox]).
         */
        fun of(owner: Password, user: Password, userRights: Rights, revision: Int): Reencryption? {
            val moves = movesToR6(owner) && movesToR6(user) && user.text.length < PADDED_BYTES
            if (revision <= LAST_RC4_REVISION && !moves) return null
            return Reencryption(owner, user, userRights).takeIf { it.keptByPdfBox() }
        }

        /**
         * [password] d'un R2 à R4 garde son sens en R6 : il s'écrit pareil dans les deux encodages
         * ([readAlikeInBothEncodings]), et SASLprep le laisse tel quel. Sur ces caractères, SASLprep n'est que sa
         * normalisation NFKC, qui change « ² » en « 2 » ou « ½ » en « 1⁄2 » (RFC 4013 : les espaces et le trait d'union
         * conditionnel qu'il change sont déjà exclus). PdfBox et Acrobat la font sur le mot de passe saisi, PDFium et
         * pdf.js non : chez eux, le mot de passe que l'utilisateur connaît n'ouvrirait plus la sortie (D-061, E4).
         */
        private fun movesToR6(password: Password): Boolean = readAlikeInBothEncodings(password) &&
            Normalizer.normalize(password.text, Normalizer.Form.NFKC) == password.text

        /**
         * [password] s'écrit pareil en ISO 8859-1 et en PDFDocEncoding : des caractères imprimables, sauf 0xA0 (« € »
         * en PDFDocEncoding, espace insécable en ISO 8859-1) et 0xAD (absent de PDFDocEncoding, trait d'union
         * conditionnel en ISO 8859-1). Les caractères de contrôle, que SASLprep refuserait de toute façon, aussi.
         */
        private fun readAlikeInBothEncodings(password: Password): Boolean = password.text.all { char ->
            char in PRINTABLE_ASCII || (char in PRINTABLE_LATIN_1 && char != SOFT_HYPHEN)
        }

        private val PRINTABLE_ASCII = ' '..'~'
        private val PRINTABLE_LATIN_1 = '\u00A1'..'\u00FF'
        private const val SOFT_HYPHEN = '\u00AD'
    }

    /**
     * PdfBox garde-t-il ces deux mots de passe pour ce qu'ils sont ? C'est lui qui en juge, sur un document vide chiffré
     * avec la même politique, puis rouvert : le mot de passe propriétaire doit l'ouvrir en propriétaire, celui de
     * l'utilisateur en utilisateur (en propriétaire s'il est le même), et, si l'utilisateur en a un, rien ne doit
     * l'ouvrir sans mot de passe. La première épreuve est la définition même ; sous PdfBox 2.0.27, la deuxième
     * l'implique (un propriétaire remplacé par l'utilisateur, l'utilisateur ouvrirait en propriétaire), et aucun
     * sabotage ne la montre seule : elle reste, pour ne pas dépendre de cette lecture de PdfBox. Ce que PdfBox change
     * sans le dire y échoue (bytecode de PdfBox-Android 2.0.27.0) :
     * - un propriétaire vide, que `prepareDocumentForEncryption` remplace par l'utilisateur ;
     * - deux mots de passe que le SASLprep de R6 (RFC 4013, appliqué aux deux) rend égaux (« pass² » et « pass2 ») :
     *   PdfBox essaie d'abord le propriétaire, l'utilisateur aurait tous les droits ;
     * - un mot de passe qu'il rend vide (le trait d'union conditionnel seul) : la sortie s'ouvrirait sans lui.
     *
     * Ce que SASLprep refuse fait lever PdfBox (`IllegalArgumentException`) : un caractère de contrôle, admis en R2 à
     * R4, d'usage privé, que l'Unicode de l'appareil ne définit pas (`Character.isDefined`), un mélange de sens
     * d'écriture que RFC 3454 interdit (de l'hébreu qui finit par des chiffres). Ce verdict dépendant de l'appareil, et
     * la méthode de PdfBox n'étant pas publique, rien de tout cela ne se refait ici.
     */
    private fun keptByPdfBox(): Boolean {
        val trial = encryptedTrial() ?: return false
        val userOpener = if (user == owner) Opener.OWNER else Opener.USER
        return openerOf(trial, owner) == Opener.OWNER &&
            openerOf(trial, user) == userOpener &&
            (user.text.isEmpty() || openerOf(trial, Password("")) == null)
    }

    /** Un document vide, chiffré par [policy], en mémoire ; nul si PdfBox refuse l'un des mots de passe. */
    private fun encryptedTrial(): ByteArray? = try {
        ByteArrayOutputStream().also { output ->
            PDDocument().use { trial ->
                trial.protect(policy())
                trial.save(output)
            }
        }.toByteArray()
    } catch (expected: IllegalArgumentException) {
        null
    }

    /** Qui [password] fait de celui qui ouvre [trial] ; nul s'il ne l'ouvre pas. */
    private fun openerOf(trial: ByteArray, password: Password): Opener? = try {
        PDDocument.load(trial, password.text).use { if (it.openedWithOwnerPassword) Opener.OWNER else Opener.USER }
    } catch (expected: InvalidPasswordException) {
        null
    }

    private enum class Opener { OWNER, USER }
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

/**
 * Le mot de passe utilisateur du chiffrement [encryption] de [document], par les calculs publics de PdfBox : retrouvé
 * d'un document ouvert par le propriétaire ([recover]), ou essayé ([opens]).
 */
internal class UserPassword(document: COSDocument, private val encryption: PDEncryption) {
    private val handler = StandardSecurityHandler()
    private val revision = encryption.revision
    private val keyBytes = keyBytesOf(encryption)

    /** Le premier identifiant du document, comme le lit PdfBox pour ouvrir ; vide s'il n'y en a pas. */
    private val documentId: ByteArray = document.documentID?.takeIf { it.size() > 0 }
        ?.let { it.getObject(0) as? COSString }?.bytes ?: ByteArray(0)

    /** [candidate] est le mot de passe utilisateur, tel quel, sans SASLprep (inaccessible dans PdfBox). */
    fun opens(candidate: String): Boolean = handler.isUserPassword(
        candidate,
        encryption.userKey,
        encryption.ownerKey,
        encryption.permissions,
        documentId,
        revision,
        keyBytes,
        encryption.isEncryptMetaData,
    )

    /**
     * Le mot de passe utilisateur, vérifié par PdfBox ; nul s'il ne peut être retrouvé avec certitude. Un refus de
     * trop, jamais un mot de passe faux :
     * - en R2 à R4, celui que porte `/O` ([fromOwnerKey]) ;
     * - en R5 et R6, `/O` et `/U` ne sont que des empreintes : le mot de passe vide, ou celui du propriétaire, comparés
     *   tels quels, sans SASLprep (inaccessible dans PdfBox). Un mot de passe que SASLprep transformerait n'est pas
     *   retrouvé.
     */
    fun recover(ownerPassword: String): String? {
        val candidates = when {
            revision <= LAST_RC4_REVISION -> listOfNotNull(fromOwnerKey(ownerPassword))
            else -> listOf("", ownerPassword)
        }
        return candidates.firstOrNull(::opens)
    }

    /**
     * R2 à R4 : `/O` porte les 32 premiers octets du mot de passe utilisateur, complétés par le remplissage normalisé,
     * chiffrés en RC4 d'une clé tirée du mot de passe propriétaire (ISO 32000-1, algorithmes 2, étape a, et 7) ;
     * déchiffrés, puis débarrassés du remplissage. Le mot de passe n'est certain que si le remplissage occupe au moins
     * deux octets, soit un mot de passe d'au plus 30 octets : sans remplissage, il peut être plus long, tronqué par la
     * norme (la sortie en R6 n'accepterait que ses 32 premiers octets) ; d'un seul octet, « ( », ce peut être son
     * dernier caractère. Reste un mot de passe de 32 octets qui finirait par « (¿ », les deux premiers octets du
     * remplissage : écarté. Ces révisions écrivent les mots de passe en ISO 8859-1, comme PdfBox les lit.
     */
    private fun fromOwnerKey(ownerPassword: String): String? {
        val owner = ownerPassword.toByteArray(Charsets.ISO_8859_1)
        val padded = handler.getUserPassword(owner, encryption.ownerKey, revision, keyBytes)
        val password = withoutPasswordPadding(padded)
        return String(password, Charsets.ISO_8859_1).takeIf { padded.size - password.size >= CERTAIN_PADDING_BYTES }
    }

    private companion object {
        /** Les octets de remplissage qui rendent certain le mot de passe d'un bloc de R2 à R4 ([fromOwnerKey]). */
        const val CERTAIN_PADDING_BYTES = 2
    }
}

/** La dernière révision du chiffrement RC4 et AES-128, où les mots de passe sont des octets complétés à [PADDED_BYTES]. */
private const val LAST_RC4_REVISION = 4
private const val PADDED_BYTES = 32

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
