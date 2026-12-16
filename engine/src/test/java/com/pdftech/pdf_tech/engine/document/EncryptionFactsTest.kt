package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.Password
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
            val facts = checkNotNull(EncryptionFacts.read(document, Password(USER)))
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
            val facts = checkNotNull(EncryptionFacts.read(document, Password(OWNER)))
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
                val facts = checkNotNull(EncryptionFacts.read(document, Password(OWNER)))
                assertWithMessage("%s octets", length)
                    .that(facts.userPassword).isEqualTo(Password(user).takeIf { known })
                assertWithMessage("%s octets", length).that(facts.canReencrypt).isEqualTo(known)
                assertWithMessage("%s octets", length).that(facts.passwordsNotKept).isFalse()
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
            checkNotNull(EncryptionFacts.read(document, Password(OWNER))).writable
        }

    /** Une page, en RC4 de 128 bits (révision 3) ou en AES-128 (version 4), dont l'utilisateur a tous les droits. */
    private fun encryptedWithEveryRight(user: String = USER, aes: Boolean = false): ByteArray = ByteArrayOutputStream().also { output ->
        PDDocument().use { document ->
            document.addPage(PDPage())
            document.protect(
                StandardProtectionPolicy(OWNER, user, AccessPermission()).apply {
                    encryptionKeyLength = KEY_128_BITS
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
        val EMBEDDED_FILES_FILTER: COSName = COSName.getPDFName("EFF")
        const val CERTAIN_USER_BYTES = 30
        const val BLOCK_BYTES = 32
        const val EXTRA_BYTES = 8
    }
}
