package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.DocumentRight
import com.pdftech.pdf_tech.engine.contract.Password
import org.junit.jupiter.api.Test

/**
 * Ce qui se rechiffre à l'identique (D-057) : les deux mots de passe tels quels. PdfBox en juge sur un document
 * d'essai, qu'il chiffre puis rouvre ; en révision 2 à 4, il faut aussi que les deux s'écrivent pareil dans les deux
 * encodages qui les lisent.
 */
class ReencryptionTest {
    private val rights = Rights(setOf(DocumentRight.PRINT, DocumentRight.MODIFY_ASSEMBLY))

    /** Le SASLprep de PdfBox juge « défini » selon l'Unicode de l'appareil (`Character.isDefined`) : un émoji passe. */
    @Test
    fun `two ordinary passwords, accents and emoji included, are kept as they are`() {
        assertThat(Reencryption.of(Password("clé 🔑"), Password("שלום"), rights, R6)).isNotNull()
        assertThat(Reencryption.of(Password("propriétaire"), Password("lecteur ü"), rights, R4)).isNotNull()
        val reencryption = checkNotNull(Reencryption.of(Password("propriétaire"), Password("lecteur ü"), rights, R6))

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
        for (revision in REVISIONS) {
            assertWithMessage("R%s", revision)
                .that(Reencryption.of(Password(""), Password("lecteur"), rights, revision)).isNull()
        }
    }

    /** Sans mot de passe d'ouverture, un propriétaire vide ne donne rien de plus : les deux restent vides. */
    @Test
    fun `two empty passwords are kept`() {
        for (revision in REVISIONS) {
            assertWithMessage("R%s", revision)
                .that(Reencryption.of(Password(""), Password(""), rights, revision)).isNotNull()
            assertWithMessage("R%s", revision)
                .that(Reencryption.of(Password("propriétaire"), Password(""), rights, revision)).isNotNull()
        }
    }

    /**
     * Admis en révision 2 à 4, refusés par le SASLprep de la révision 6, pour l'un comme pour l'autre : un caractère de
     * contrôle, un caractère d'usage privé, de l'hébreu qui finit par des chiffres (RFC 3454 §6 : un texte de droite à
     * gauche commence et finit par un tel caractère).
     */
    @Test
    fun `a password that SASLprep refuses is not re-encrypted`() {
        val refused = listOf("a\u0007b", "a\u0001", "${PRIVATE_USE}clé", "שלום123")

        for (text in refused) {
            for (revision in REVISIONS) {
                assertWithMessage("propriétaire %s, R%s", codePoints(text), revision)
                    .that(Reencryption.of(Password(text), Password("lecteur"), rights, revision)).isNull()
                assertWithMessage("utilisateur %s, R%s", codePoints(text), revision)
                    .that(Reencryption.of(Password("propriétaire"), Password(text), rights, revision)).isNull()
            }
        }
    }

    /**
     * SASLprep (RFC 4013), que PdfBox applique aux deux en R6, fait de « ² » un « 2 » : la sortie, que PdfBox essaie
     * d'ouvrir d'abord en propriétaire, donnerait tous les droits à qui tape le mot de passe utilisateur.
     */
    @Test
    fun `two passwords that SASLprep makes equal are not re-encrypted`() {
        for (revision in REVISIONS) {
            assertWithMessage("R%s", revision)
                .that(Reencryption.of(Password("pass²"), Password("pass2"), rights, revision)).isNull()
        }
    }

    /**
     * SASLprep efface le trait d'union conditionnel : seul, il fait un mot de passe vide. Propriétaire, la sortie
     * s'ouvrirait en propriétaire sans mot de passe ; utilisateur, elle s'ouvrirait sans lui.
     */
    @Test
    fun `a password that SASLprep empties is not re-encrypted`() {
        assertThat(Reencryption.of(Password(SOFT_HYPHEN), Password("lecteur"), rights, R6)).isNull()
        assertThat(Reencryption.of(Password("propriétaire"), Password(SOFT_HYPHEN), rights, R6)).isNull()
    }

    /**
     * En révision 2 à 4, un mot de passe est fait d'octets, que PdfBox lit en ISO 8859-1 et la norme en
     * PDFDocEncoding : 0xA0 et 0xAD n'y sont pas le même caractère, ce que l'utilisateur tape est incertain. En R6, du
     * texte : le même mot de passe s'y garde, SASLprep en faisant une espace et rien, au chiffrement comme à
     * l'ouverture.
     */
    @Test
    fun `a byte that the two encodings of revisions 2 to 4 read apart is not re-encrypted from them`() {
        for (text in listOf("a${NO_BREAK_SPACE}b", "mot${SOFT_HYPHEN}passe")) {
            assertWithMessage("propriétaire %s, R4", codePoints(text))
                .that(Reencryption.of(Password(text), Password("lecteur"), rights, R4)).isNull()
            assertWithMessage("utilisateur %s, R4", codePoints(text))
                .that(Reencryption.of(Password("propriétaire"), Password(text), rights, R4)).isNull()
            assertWithMessage("propriétaire %s, R6", codePoints(text))
                .that(Reencryption.of(Password(text), Password("lecteur"), rights, R6)).isNotNull()
            assertWithMessage("utilisateur %s, R6", codePoints(text))
                .that(Reencryption.of(Password("propriétaire"), Password(text), rights, R6)).isNotNull()
        }
    }

    /**
     * De R4 à R6, SASLprep normalise en NFKC ce qui était des octets : « pass² » s'ouvrirait chez Acrobat, qui prépare
     * de même le mot de passe saisi, mais plus chez PDFium ni pdf.js, qui ne le préparent pas (D-061, E4). En R6 déjà,
     * le sens du mot de passe est celui de SASLprep, avant comme après.
     */
    @Test
    fun `a password of revisions 2 to 4 that NFKC changes is not re-encrypted from them`() {
        for (text in listOf("pass²", "½ part", "ºC", "µ")) {
            assertWithMessage("propriétaire %s, R4", codePoints(text))
                .that(Reencryption.of(Password(text), Password("lecteur"), rights, R4)).isNull()
            assertWithMessage("utilisateur %s, R4", codePoints(text))
                .that(Reencryption.of(Password("propriétaire"), Password(text), rights, R4)).isNull()
            assertWithMessage("propriétaire %s, R6", codePoints(text))
                .that(Reencryption.of(Password(text), Password("lecteur"), rights, R6)).isNotNull()
        }
    }

    private fun codePoints(text: String): List<Int> = text.codePoints().toArray().toList()

    private companion object {
        const val AES_256_BITS = 256
        const val R4 = 4
        const val R6 = 6
        val REVISIONS = listOf(R4, R6)
        const val NO_BREAK_SPACE = "\u00A0"
        const val SOFT_HYPHEN = "\u00AD"
        const val PRIVATE_USE = "\uE000"
    }
}
