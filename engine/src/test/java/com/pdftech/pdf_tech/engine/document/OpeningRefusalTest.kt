package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.Refusal
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * Le motif d'une analyse qui a échoué, selon le gestionnaire de chiffrement que demande le fichier. Les fichiers du
 * corpus en prouvent chaque branche sous Android (`DocumentOpenerTest`) ; ici, la règle de SASLprep, dont aucun
 * fichier ne montre la limite de révision : PdfBox n'applique SASLprep qu'à partir de la révision 5.
 */
class OpeningRefusalTest {
    private val saslPrep = IllegalArgumentException("caractère interdit par SASLprep")

    @Test
    fun `a password that SASLprep refuses is wrong, from revision 5 on`() {
        for (revision in 5..6) {
            assertThat(DocumentOpener.refusalOf(STANDARD, revision, passwordGiven = true, saslPrep))
                .isEqualTo(Refusal.WrongPassword)
        }
    }

    @Test
    fun `the same cause is an unreadable file before revision 5, without a password, or of another type`() {
        assertThat(DocumentOpener.refusalOf(STANDARD, 4, passwordGiven = true, saslPrep)).isEqualTo(Refusal.Unreadable)
        assertThat(DocumentOpener.refusalOf(STANDARD, 6, passwordGiven = false, saslPrep)).isEqualTo(Refusal.Unreadable)
        assertThat(DocumentOpener.refusalOf(STANDARD, 6, passwordGiven = true, IOException("autre")))
            .isEqualTo(Refusal.Unreadable)
        assertThat(DocumentOpener.refusalOf(STANDARD, 6, passwordGiven = true, null)).isEqualTo(Refusal.Unreadable)
    }

    @Test
    fun `the handler names the refusal`() {
        assertThat(DocumentOpener.refusalOf(null, 0, passwordGiven = true, saslPrep)).isEqualTo(Refusal.Unreadable)
        assertThat(DocumentOpener.refusalOf("Adobe.PubSec", 0, passwordGiven = false, null))
            .isEqualTo(Refusal.CertificateEncryption)
        assertThat(DocumentOpener.refusalOf("Inconnu", 6, passwordGiven = true, saslPrep))
            .isEqualTo(Refusal.UnknownEncryption)
    }

    private companion object {
        const val STANDARD = "Standard"
    }
}
