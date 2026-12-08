package com.pdftech.pdf_tech.engine.contract

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** R-16 : un mot de passe ne s'écrit nulle part par mégarde. */
class PasswordTest {
    @Test
    fun `its text is never in its string, nor in that of what holds it`() {
        val password = Password("motdepasse-secret")

        assertThat(password.toString()).doesNotContain("motdepasse-secret")
        assertThat(listOf(password).toString()).doesNotContain("motdepasse-secret")
        assertThat(Holder(password).toString()).doesNotContain("motdepasse-secret")
    }

    @Test
    fun `two passwords of the same text are equal, and no other`() {
        assertThat(Password("a")).isEqualTo(Password("a"))
        assertThat(Password("a").hashCode()).isEqualTo(Password("a").hashCode())
        assertThat(Password("a")).isNotEqualTo(Password("b"))
    }

    private data class Holder(val password: Password)
}
