package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.Password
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

    /** Une page, en RC4 de 128 bits (révision 3), dont l'utilisateur a tous les droits. */
    private fun encryptedWithEveryRight(): ByteArray = ByteArrayOutputStream().also { output ->
        PDDocument().use { document ->
            document.addPage(PDPage())
            document.protect(
                StandardProtectionPolicy(OWNER, USER, AccessPermission()).apply {
                    encryptionKeyLength = RC4_128_BITS
                    isPreferAES = false
                },
            )
            document.save(output)
        }
    }.toByteArray()

    private companion object {
        const val OWNER = "proprio"
        const val USER = "lecteur"
        const val RC4_128_BITS = 128
    }
}
