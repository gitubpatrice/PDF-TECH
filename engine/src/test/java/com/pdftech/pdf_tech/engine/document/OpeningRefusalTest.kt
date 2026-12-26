package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.Refusal
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * Le motif d'une analyse qui a échoué, selon le gestionnaire de chiffrement que demande le fichier. Les fichiers du
 * corpus en prouvent chaque branche sous Android (`DocumentOpenerTest`) ; ici, la règle de SASLprep : PdfBox ne
 * l'applique qu'en révision 6, et `validatePerms` lève la même exception, en révisions 5 et 6, quand `/Perms` manque.
 */
class OpeningRefusalTest {
    private val saslPrep = IllegalArgumentException("caractère interdit par SASLprep")

    @Test
    fun `a password that SASLprep refuses is wrong, in revision 6 with its Perms`() {
        assertThat(DocumentOpener.refusalOf(STANDARD, 6, hasPerms = true, passwordGiven = true, saslPrep))
            .isEqualTo(Refusal.WrongPassword)
    }

    @Test
    fun `the same cause is an unreadable file in revision 5, without Perms, or without a password`() {
        for (revision in 4..5) {
            assertThat(DocumentOpener.refusalOf(STANDARD, revision, hasPerms = true, passwordGiven = true, saslPrep))
                .isEqualTo(Refusal.Unreadable)
        }
        for (revision in 5..6) {
            assertThat(DocumentOpener.refusalOf(STANDARD, revision, hasPerms = false, passwordGiven = true, saslPrep))
                .isEqualTo(Refusal.Unreadable)
        }
        assertThat(DocumentOpener.refusalOf(STANDARD, 6, hasPerms = true, passwordGiven = false, saslPrep))
            .isEqualTo(Refusal.Unreadable)
    }

    @Test
    fun `another cause is an unreadable file`() {
        assertThat(DocumentOpener.refusalOf(STANDARD, 6, hasPerms = true, passwordGiven = true, IOException("autre")))
            .isEqualTo(Refusal.Unreadable)
        assertThat(DocumentOpener.refusalOf(STANDARD, 6, hasPerms = true, passwordGiven = true, null))
            .isEqualTo(Refusal.Unreadable)
    }

    @Test
    fun `the handler names the refusal`() {
        assertThat(DocumentOpener.refusalOf(null, 0, hasPerms = false, passwordGiven = true, saslPrep))
            .isEqualTo(Refusal.Unreadable)
        assertThat(DocumentOpener.refusalOf("Adobe.PubSec", 0, hasPerms = false, passwordGiven = false, null))
            .isEqualTo(Refusal.CertificateEncryption)
        assertThat(DocumentOpener.refusalOf("Inconnu", 6, hasPerms = true, passwordGiven = true, saslPrep))
            .isEqualTo(Refusal.UnknownEncryption)
    }

    private companion object {
        const val STANDARD = "Standard"
    }
}
