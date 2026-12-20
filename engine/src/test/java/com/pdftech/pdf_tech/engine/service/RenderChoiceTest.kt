package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.EncryptionProbe
import com.pdftech.pdf_tech.engine.document.HiddenRevision
import com.pdftech.pdf_tech.engine.service.RenderChoice.Original
import com.pdftech.pdf_tech.engine.service.RenderChoice.Rewritten
import org.junit.jupiter.api.Test

/**
 * Le choix du rendu d'une session (D-062, B.5, point 1), sur ce que disent la sonde et la détection. Les appareils
 * prouvent que la session le suit (`SessionEncryptionTest`, `SessionRevisionsTest`).
 */
class RenderChoiceTest {
    @Test
    fun `a file that the probe refuses is refused, never given to PdfRenderer`() {
        val reasons = listOf(
            Refusal.PasswordRequired,
            Refusal.WrongPassword,
            Refusal.CertificateEncryption,
            Refusal.UnknownEncryption,
        )
        for (reason in reasons) {
            for (revision in HiddenRevision.entries) {
                for (takesPassword in listOf(true, false)) {
                    assertThat(RenderChoice.of(EncryptionProbe.Refused(reason), GIVEN, revision, takesPassword))
                        .isEqualTo(RenderChoice.Refused(reason))
                }
            }
        }
    }

    @Test
    fun `a file in clear, or opened by the empty password, is shown without the password given`() {
        for (encryption in listOf(null, EncryptionProbe.OpensWithoutPassword)) {
            for (takesPassword in listOf(true, false)) {
                assertThat(RenderChoice.of(encryption, GIVEN, HiddenRevision.NONE, takesPassword))
                    .isEqualTo(Original(password = null, hidesRevisions = false))
                assertThat(RenderChoice.of(encryption, GIVEN, HiddenRevision.HIDDEN, takesPassword))
                    .isEqualTo(Rewritten(otherwise = Original(password = null, hidesRevisions = true)))
                assertThat(RenderChoice.of(encryption, GIVEN, HiddenRevision.UNKNOWN, takesPassword))
                    .isEqualTo(Original(password = null, hidesRevisions = true))
            }
        }
    }

    @Test
    fun `the password that opens the file goes to a PdfRenderer that takes one`() {
        assertThat(RenderChoice.of(EncryptionProbe.OpensWithPassword, GIVEN, HiddenRevision.NONE, takesPassword = true))
            .isEqualTo(Original(GIVEN, hidesRevisions = false))
        assertThat(RenderChoice.of(EncryptionProbe.OpensWithPassword, GIVEN, HiddenRevision.HIDDEN, takesPassword = true))
            .isEqualTo(Rewritten(otherwise = Original(GIVEN, hidesRevisions = true)))
        assertThat(RenderChoice.of(EncryptionProbe.OpensWithPassword, GIVEN, HiddenRevision.UNKNOWN, takesPassword = true))
            .isEqualTo(Original(GIVEN, hidesRevisions = true))
    }

    @Test
    fun `only the copy shows a file that needs its password to a PdfRenderer that takes none, whatever its revisions`() {
        for (revision in HiddenRevision.entries) {
            assertThat(RenderChoice.of(EncryptionProbe.OpensWithPassword, GIVEN, revision, takesPassword = false))
                .isEqualTo(Rewritten(otherwise = null))
        }
    }

    @Test
    fun `a file that PdfBox does not read goes to PdfRenderer as before, with the password if it takes one`() {
        assertThat(RenderChoice.of(EncryptionProbe.Unread, GIVEN, HiddenRevision.NONE, takesPassword = true))
            .isEqualTo(Original(GIVEN, hidesRevisions = false))
        assertThat(RenderChoice.of(EncryptionProbe.Unread, GIVEN, HiddenRevision.NONE, takesPassword = false))
            .isEqualTo(Original(password = null, hidesRevisions = false))
        assertThat(RenderChoice.of(EncryptionProbe.Unread, null, HiddenRevision.NONE, takesPassword = true))
            .isEqualTo(Original(password = null, hidesRevisions = false))
        // La copie ne le lirait pas davantage : une révision cachée ou inconnue se dit.
        assertThat(RenderChoice.of(EncryptionProbe.Unread, GIVEN, HiddenRevision.HIDDEN, takesPassword = true))
            .isEqualTo(Original(GIVEN, hidesRevisions = true))
        assertThat(RenderChoice.of(EncryptionProbe.Unread, GIVEN, HiddenRevision.UNKNOWN, takesPassword = false))
            .isEqualTo(Original(password = null, hidesRevisions = true))
    }

    private companion object {
        val GIVEN = Password("donné")
    }
}
