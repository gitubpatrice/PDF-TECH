package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.EncryptionProbe
import com.pdftech.pdf_tech.engine.document.HiddenRevision
import com.pdftech.pdf_tech.engine.service.RenderChoice.Original
import com.pdftech.pdf_tech.engine.service.RenderChoice.Rewrite
import com.pdftech.pdf_tech.engine.service.RenderChoice.Rewritten
import org.junit.jupiter.api.Test

/**
 * Le choix du rendu d'une session (D-062, B.5, point 1 ; B.5.3, point 2), sur ce que disent la sonde et la détection :
 * toute la table, pour un PdfRenderer qui prend un mot de passe ou non, et qu'un refus perd ou non. Les appareils
 * prouvent que la session le suit (`SessionEncryptionTest`, `SessionRevisionsTest`, `SessionCopyTest`).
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
                for ((takesPassword, refusalSpoils) in RENDERERS) {
                    assertThat(RenderChoice.of(EncryptionProbe.Refused(reason), GIVEN, revision, takesPassword, refusalSpoils))
                        .isEqualTo(RenderChoice.Refused(reason))
                }
            }
        }
    }

    @Test
    fun `a file in clear is shown without the password given, and without a rescue copy`() {
        for ((takesPassword, refusalSpoils) in RENDERERS) {
            val choice = { revision: HiddenRevision -> RenderChoice.of(null, GIVEN, revision, takesPassword, refusalSpoils) }
            assertThat(choice(HiddenRevision.NONE)).isEqualTo(Original(password = null, hidesRevisions = false, rescue = null))
            assertThat(choice(HiddenRevision.HIDDEN))
                .isEqualTo(Rewritten(Rewrite(null), otherwise = Original(password = null, hidesRevisions = true, rescue = null)))
            assertThat(choice(HiddenRevision.UNKNOWN)).isEqualTo(Original(password = null, hidesRevisions = true, rescue = null))
        }
    }

    @Test
    fun `a file opened by the empty password is shown without the password given, the copy coming if PdfRenderer refuses it`() {
        for (takesPassword in listOf(true, false)) {
            val choice = { revision: HiddenRevision ->
                RenderChoice.of(EncryptionProbe.OpensWithoutPassword, GIVEN, revision, takesPassword, refusalSpoils = false)
            }
            assertThat(choice(HiddenRevision.NONE)).isEqualTo(Original(password = null, hidesRevisions = false, RESCUE))
            assertThat(choice(HiddenRevision.HIDDEN))
                .isEqualTo(Rewritten(Rewrite(null), otherwise = Original(password = null, hidesRevisions = true, rescue = null)))
            assertThat(choice(HiddenRevision.UNKNOWN)).isEqualTo(Original(password = null, hidesRevisions = true, RESCUE))
        }
    }

    @Test
    fun `where a refusal spoils PdfRenderer, a file opened by the empty password is copied first, the original otherwise`() {
        for (revision in HiddenRevision.entries) {
            assertThat(RenderChoice.of(EncryptionProbe.OpensWithoutPassword, GIVEN, revision, takesPassword = false, refusalSpoils = true))
                .isEqualTo(
                    Rewritten(Rewrite(null), otherwise = Original(null, hidesRevisions = revision != HiddenRevision.NONE, rescue = null)),
                )
        }
    }

    @Test
    fun `the password that opens the file goes to a PdfRenderer that takes one, the copy with it if PdfRenderer refuses`() {
        val choice = { revision: HiddenRevision ->
            RenderChoice.of(EncryptionProbe.OpensWithPassword, GIVEN, revision, takesPassword = true, refusalSpoils = false)
        }
        assertThat(choice(HiddenRevision.NONE)).isEqualTo(Original(GIVEN, hidesRevisions = false, rescue = Rewrite(GIVEN)))
        assertThat(choice(HiddenRevision.HIDDEN))
            .isEqualTo(Rewritten(Rewrite(GIVEN), otherwise = Original(GIVEN, hidesRevisions = true, rescue = null)))
        assertThat(choice(HiddenRevision.UNKNOWN)).isEqualTo(Original(GIVEN, hidesRevisions = true, rescue = Rewrite(GIVEN)))
    }

    @Test
    fun `only the copy shows a file that needs its password to a PdfRenderer that takes none, whatever its revisions`() {
        for (revision in HiddenRevision.entries) {
            for (refusalSpoils in listOf(true, false)) {
                assertThat(RenderChoice.of(EncryptionProbe.OpensWithPassword, GIVEN, revision, takesPassword = false, refusalSpoils))
                    .isEqualTo(Rewritten(Rewrite(GIVEN), otherwise = null))
            }
        }
    }

    /**
     * Là où PdfRenderer prend un mot de passe, il en juge seul : son refus le dira faux ou requis. Ailleurs, aucun ne
     * l'atteint (B.5.4.3).
     */
    @Test
    fun `a file that PdfBox does not read goes to PdfRenderer as before, with the password if it takes one, never copied`() {
        for (refusalSpoils in listOf(true, false)) {
            val choice = { password: Password?, revision: HiddenRevision, takesPassword: Boolean ->
                RenderChoice.of(EncryptionProbe.Unread, password, revision, takesPassword, refusalSpoils)
            }
            assertThat(choice(GIVEN, HiddenRevision.NONE, true))
                .isEqualTo(Original(GIVEN, hidesRevisions = false, rescue = null, judgesPassword = true))
            assertThat(choice(GIVEN, HiddenRevision.NONE, false)).isEqualTo(Original(null, hidesRevisions = false, rescue = null))
            assertThat(choice(null, HiddenRevision.NONE, true))
                .isEqualTo(Original(null, hidesRevisions = false, rescue = null, judgesPassword = true))
            // La copie ne le lirait pas davantage : une révision cachée ou inconnue se dit.
            assertThat(choice(GIVEN, HiddenRevision.HIDDEN, true))
                .isEqualTo(Original(GIVEN, hidesRevisions = true, rescue = null, judgesPassword = true))
            assertThat(choice(GIVEN, HiddenRevision.UNKNOWN, false)).isEqualTo(Original(null, hidesRevisions = true, rescue = null))
        }
    }

    private companion object {
        val GIVEN = Password("donné")

        /** La copie de secours d'un chiffré ouvert sans mot de passe. */
        val RESCUE = Rewrite(null)

        /**
         * Les PdfRenderer que la table distingue : `(takesPassword, refusalSpoils)`. Un refus ne perd que celui d'Android
         * 8, qui ne prend pas de mot de passe ; mais le choix ne le suppose pas.
         */
        val RENDERERS = listOf(true to false, false to false, false to true, true to true)
    }
}
