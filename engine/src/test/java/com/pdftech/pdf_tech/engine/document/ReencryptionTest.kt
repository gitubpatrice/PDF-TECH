package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.DocumentRight
import com.pdftech.pdf_tech.engine.contract.Password
import org.junit.jupiter.api.Test

/**
 * Ce qui se rechiffre à l'identique (D-057) : les deux mots de passe tels quels, ce que PdfBox ne fait pas d'un
 * propriétaire vide (remplacé par l'utilisateur) ni d'un mot de passe que refuse son SASLprep de révision 6.
 */
class ReencryptionTest {
    private val rights = Rights(setOf(DocumentRight.PRINT, DocumentRight.MODIFY_ASSEMBLY))

    /** Le SASLprep de PdfBox juge « défini » selon l'Unicode de l'appareil (`Character.isDefined`) : un émoji passe. */
    @Test
    fun `two ordinary passwords, accents and emoji included, are kept as they are`() {
        assertThat(Reencryption.of(Password("clé 🔑"), Password("שלום"), rights)).isNotNull()
        val reencryption = checkNotNull(Reencryption.of(Password("propriétaire"), Password("lecteur ü"), rights))

        val policy = reencryption.policy()
        assertThat(policy.ownerPassword).isEqualTo("propriétaire")
        assertThat(policy.userPassword).isEqualTo("lecteur ü")
        assertThat(policy.encryptionKeyLength).isEqualTo(AES_256_BITS)
        assertThat(policy.permissions.canPrint()).isTrue()
        assertThat(policy.permissions.canAssembleDocument()).isTrue()
        assertThat(policy.permissions.canModify()).isFalse()
    }

    /** PdfBox le remplacerait par l'utilisateur : qui tape le mot de passe d'ouverture aurait tous les droits. */
    @Test
    fun `an empty owner password with a user password is not re-encrypted`() {
        assertThat(Reencryption.of(Password(""), Password("lecteur"), rights)).isNull()
    }

    /** Sans mot de passe d'ouverture, un propriétaire vide ne donne rien de plus : les deux restent vides. */
    @Test
    fun `two empty passwords are kept`() {
        assertThat(Reencryption.of(Password(""), Password(""), rights)).isNotNull()
        assertThat(Reencryption.of(Password("propriétaire"), Password(""), rights)).isNotNull()
    }

    /**
     * Admis en révision 2 à 4, refusés par le SASLprep de la révision 6, pour l'un comme pour l'autre : un caractère de
     * contrôle, un caractère d'usage privé, de l'hébreu qui finit par des chiffres (RFC 3454 §6 : un texte de droite à
     * gauche commence et finit par un tel caractère).
     */
    @Test
    fun `a password that SASLprep refuses is not re-encrypted`() {
        val refused = listOf("a\u0007b", "a\u0001", "clé", "שלום123")

        for (text in refused) {
            val codePoints = text.codePoints().toArray().toList()
            assertWithMessage("propriétaire %s", codePoints)
                .that(Reencryption.of(Password(text), Password("lecteur"), rights)).isNull()
            assertWithMessage("utilisateur %s", codePoints)
                .that(Reencryption.of(Password("propriétaire"), Password(text), rights)).isNull()
        }
    }

    private companion object {
        const val AES_256_BITS = 256
    }
}
