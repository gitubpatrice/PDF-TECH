package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Passwords
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream

/**
 * Qui a ouvert un document chiffré : le mot de passe, pas les droits. Un `/P` qui accorde tout donne à l'utilisateur
 * les droits du propriétaire, pas son mot de passe ; le prendre pour lui, ce serait prétendre retrouver le mot de
 * passe utilisateur, et rechiffrer en perdant celui du propriétaire.
 */
class EncryptionFactsTest {
    private val input = encryptedWithEveryRight()

    @Test
    fun `a user granted every right is not the owner and knows no password to re-encrypt with`() {
        PDDocument.load(input, USER).use { document ->
            assertThat(document.openedWithOwnerPassword).isFalse()
            val facts = checkNotNull(EncryptionFacts.read(document, Passwords(Password(USER))))
            assertThat(facts.openedAsOwner).isFalse()
            assertThat(facts.userPassword).isNull()
            assertThat(facts.canReencrypt).isFalse()
            assertThat(facts.rights).isEqualTo(Rights.ALL)
        }
    }

    @Test
    fun `the owner of the same document finds the user password back`() {
        PDDocument.load(input, OWNER).use { document ->
            assertThat(document.openedWithOwnerPassword).isTrue()
            val facts = checkNotNull(EncryptionFacts.read(document, Passwords(Password(OWNER))))
            assertThat(facts.openedAsOwner).isTrue()
            assertThat(facts.userPassword).isEqualTo(Password(USER))
            assertThat(facts.canReencrypt).isTrue()
        }
    }

    /**
     * En R2 à R4, `/O` ne garde que les 32 premiers octets du mot de passe utilisateur, et le remplissage qui les
     * complète commence par « ( » : le mot de passe n'est certain que s'il en reste au moins deux octets. Au-delà de 30,
     * il n'est pas retrouvé, et le document ne se rechiffre pas : un refus de trop, jamais un mot de passe faux.
     */
    @Test
    fun `the owner finds back a user password of at most 30 bytes, and no longer one`() {
        for (length in listOf(CERTAIN_USER_BYTES, CERTAIN_USER_BYTES + 1, BLOCK_BYTES, BLOCK_BYTES + EXTRA_BYTES)) {
            val user = USER + "x".repeat(length - USER.length)
            val known = length <= CERTAIN_USER_BYTES
            PDDocument.load(encryptedWithEveryRight(user), OWNER).use { document ->
                val facts = checkNotNull(EncryptionFacts.read(document, Passwords(Password(OWNER))))
                assertWithMessage("%s octets", length)
                    .that(facts.userPassword).isEqualTo(Password(user).takeIf { known })
                assertWithMessage("%s octets", length).that(facts.canReencrypt).isEqualTo(known)
                assertWithMessage("%s octets", length).that(facts.passwordsNotKept).isFalse()
            }
        }
    }

    /** En R6, `/O` et `/U` ne sont que des empreintes : le mot de passe utilisateur ne se retrouve pas, il se donne. */
    @Test
    fun `a user password given apart re-encrypts what the owner's alone cannot`() {
        PDDocument.load(encryptedWithEveryRight(keyBits = KEY_256_BITS), OWNER).use { document ->
            assertThat(EncryptionFacts.refusalOf(document, Password(USER))).isNull()

            val alone = checkNotNull(EncryptionFacts.read(document, Passwords(Password(OWNER))))
            val given = checkNotNull(EncryptionFacts.read(document, Passwords(Password(OWNER), Password(USER))))

            assertThat(alone.canReencrypt).isFalse()
            assertThat(given.userPassword).isEqualTo(Password(USER))
            assertThat(given.canReencrypt).isTrue()
        }
    }

    /** Celui du propriétaire, tapé deux fois, ouvre le document, mais les destinataires n'ouvriraient plus la sortie. */
    @Test
    fun `a password that is not the user's is refused, the owner's typed twice included`() {
        for (keyBits in listOf(KEY_128_BITS, KEY_256_BITS)) {
            val encrypted = encryptedWithEveryRight(keyBits = keyBits)
            PDDocument.load(encrypted, OWNER).use { document ->
                for (other in listOf(OWNER, "", "autre")) {
                    assertWithMessage("%s bits, « %s »", keyBits, other)
                        .that(EncryptionFacts.refusalOf(document, Password(other))).isEqualTo(Refusal.WrongUserPassword)
                }
            }
            PDDocument.load(encrypted, USER).use { document ->
                assertWithMessage("%s bits", keyBits)
                    .that(EncryptionFacts.refusalOf(document, Password(USER))).isEqualTo(Refusal.NotTheOwnerPassword)
            }
        }
    }

    @Test
    fun `a document in clear needs no second password`() {
        PDDocument().use { assertThat(EncryptionFacts.refusalOf(it, Password(USER))).isNull() }
    }

    /**
     * R2 à R4 ne lisent que 32 octets d'un mot de passe : un autre au même début ouvre aussi le document. La sortie, elle,
     * les lit tous : rechiffrée avec ce qui a été donné, elle pourrait refuser le vrai.
     */
    @Test
    fun `a user password given apart is sure below 32 bytes only, in an old encryption`() {
        for (length in listOf(BLOCK_BYTES - 1, BLOCK_BYTES, BLOCK_BYTES + EXTRA_BYTES)) {
            val user = Password(USER + "x".repeat(length - USER.length))
            PDDocument.load(encryptedWithEveryRight(user.text), OWNER).use { document ->
                val facts = checkNotNull(EncryptionFacts.read(document, Passwords(Password(OWNER), user)))

                assertWithMessage("%s octets", length).that(EncryptionFacts.refusalOf(document, user)).isNull()
                assertWithMessage("%s octets", length).that(facts.canReencrypt).isEqualTo(length < BLOCK_BYTES)
                assertWithMessage("%s octets", length).that(facts.passwordsNotKept).isEqualTo(length >= BLOCK_BYTES)
            }
        }
    }

    /**
     * Dès la version 4, PdfBox laisse en clair ce que `/StmF` ou `/StrF` dit `/Identity` (ou ne dit pas), mais chiffre
     * tout ce qu'il écrit, et il ignore `/EFF` : il n'écrit pas ces chiffrements comme il les lit (D-061, E4). Avant la
     * version 4, ces noms ne comptent pas, ni pour lui ni pour la norme.
     */
    @Test
    fun `PdfBox writes an encryption as it reads it, unless a filter of version 4 sets something apart`() {
        val apart = listOf<Pair<String, (COSDictionary) -> Unit>>(
            "flux en clair" to { it.setItem(COSName.STM_F, COSName.IDENTITY) },
            "chaînes en clair" to { it.setItem(COSName.STR_F, COSName.IDENTITY) },
            "flux sans filtre nommé" to { it.removeItem(COSName.STM_F) },
            "pièces jointes à part" to { it.setItem(EMBEDDED_FILES_FILTER, COSName.getPDFName("AutreCF")) },
        )
        val aes = encryptedWithEveryRight(aes = true)

        assertThat(writable(aes)).isTrue()
        assertThat(writable(aes) { it.setItem(EMBEDDED_FILES_FILTER, COSName.getPDFName("StdCF")) }).isTrue()
        for ((what, change) in apart) assertWithMessage(what).that(writable(aes, change)).isFalse()
        assertThat(writable(input) { it.setItem(COSName.STM_F, COSName.IDENTITY) }).isTrue()
    }

    /** [EncryptionFacts.writable] de [input] ouvert par le propriétaire, son chiffrement changé par [change]. */
    private fun writable(input: ByteArray, change: (COSDictionary) -> Unit = {}): Boolean =
        PDDocument.load(input, OWNER).use { document ->
            change(document.encryption.cosObject)
            checkNotNull(EncryptionFacts.read(document, Passwords(Password(OWNER)))).writable
        }

    /**
     * Une page, dont l'utilisateur a tous les droits : en RC4 de 128 bits (révision 3), en AES-128 si [aes] (version 4), ou
     * en AES-256 (révision 6) si [keyBits] le dit.
     */
    private fun encryptedWithEveryRight(
        user: String = USER,
        aes: Boolean = false,
        keyBits: Int = KEY_128_BITS,
    ): ByteArray = ByteArrayOutputStream().also { output ->
        PDDocument().use { document ->
            document.addPage(PDPage())
            document.protect(
                StandardProtectionPolicy(OWNER, user, AccessPermission()).apply {
                    encryptionKeyLength = keyBits
                    isPreferAES = aes
                },
            )
            document.save(output)
        }
    }.toByteArray()

    private companion object {
        const val OWNER = "proprio"
        const val USER = "lecteur"
        const val KEY_128_BITS = 128
        const val KEY_256_BITS = 256
        val EMBEDDED_FILES_FILTER: COSName = COSName.getPDFName("EFF")
        const val CERTAIN_USER_BYTES = 30
        const val BLOCK_BYTES = 32
        const val EXTRA_BYTES = 8
    }
}
