package com.pdftech.pdf_tech.ui.common

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.AllowedChanges
import com.pdftech.pdf_tech.engine.contract.DocumentRight
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Passwords
import com.pdftech.pdf_tech.engine.contract.Refusal
import org.junit.jupiter.api.Test

/** Quel mot de passe demander, et quand n'en demander aucun (D-063, F4). */
class PasswordNeedTest {
    private val denied = Refusal.RightDenied(DocumentRight.MODIFY_ASSEMBLY)

    @Test
    fun `each reason a password lifts asks for the right one`() {
        val asked = mapOf(
            Refusal.PasswordRequired to PasswordNeed.OPENING,
            Refusal.WrongPassword to PasswordNeed.OPENING,
            denied to PasswordNeed.OWNER,
            Refusal.RepairNeedsBothPasswords to PasswordNeed.BOTH,
            Refusal.NotTheOwnerPassword to PasswordNeed.BOTH,
            Refusal.WrongUserPassword to PasswordNeed.BOTH,
        )
        for ((reason, need) in asked) assertWithMessage("%s", reason).that(need(reason)).isEqualTo(need)
    }

    /** Ouvert par l'utilisateur, un document abîmé refuse deux choses ; les deux mots de passe lèvent les deux. */
    @Test
    fun `the reason that asks the most prevails, whatever the order`() {
        assertThat(need(denied, Refusal.RepairNeedsBothPasswords)).isEqualTo(PasswordNeed.BOTH)
        assertThat(need(Refusal.RepairNeedsBothPasswords, denied)).isEqualTo(PasswordNeed.BOTH)
    }

    /** L'utilisateur chercherait en vain le mot de passe d'un document certifié. */
    @Test
    fun `a single reason no password lifts asks for none`() {
        assertThat(need(denied, Refusal.Certified(AllowedChanges.NONE))).isNull()
        assertThat(need(Refusal.Unreadable)).isNull()
        assertThat(ToolProblem.Failed(Failure.Internal).passwordNeed(answered = null)).isNull()
    }

    /** Celui du propriétaire, faux, n'ouvre rien : redemander « le mot de passe » ferait taper celui de l'ouverture. */
    @Test
    fun `a password that opens nothing is asked again as it was`() {
        for (need in PasswordNeed.entries) assertThat(need(Refusal.WrongPassword, answered = need)).isEqualTo(need)
    }

    @Test
    fun `what is typed serves once complete`() {
        val one = PasswordEntry(PasswordNeed.OWNER)
        assertThat(one.passwords).isNull()
        one.opening = "a"
        assertThat(one.passwords).isEqualTo(Passwords(Password("a")))

        val two = PasswordEntry(PasswordNeed.BOTH).apply { opening = "a" }
        assertThat(two.passwords).isNull()
        two.user = "b"
        assertThat(two.passwords).isEqualTo(Passwords(Password("a"), Password("b")))
    }

    private fun need(vararg reasons: Refusal, answered: PasswordNeed? = null) =
        ToolProblem.Refused(reasons.toList()).passwordNeed(answered)
}
