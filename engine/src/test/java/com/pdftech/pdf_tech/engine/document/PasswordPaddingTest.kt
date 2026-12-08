package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** Le remplissage des mots de passe de R2 à R4 (ISO 32000-1 §7.6.3.3, algorithme 2, étape a), ôté du bloc de `/O`. */
class PasswordPaddingTest {

    @Test
    fun `the empty password is the padding alone`() {
        assertThat(withoutPasswordPadding(PADDING)).isEmpty()
    }

    @Test
    fun `a password is followed by the start of the padding`() {
        val password = "abc".toByteArray(Charsets.ISO_8859_1)

        assertThat(withoutPasswordPadding(password + PADDING.copyOf(32 - 3))).isEqualTo(password)
    }

    @Test
    fun `a block that ends with no padding is the password itself`() {
        val block = ByteArray(32) { 'a'.code.toByte() }

        assertThat(withoutPasswordPadding(block)).isEqualTo(block)
    }

    @Test
    fun `a block longer than the padding is never read past it`() {
        val block = PADDING + ByteArray(8)

        assertThat(withoutPasswordPadding(block)).isEqualTo(block)
    }

    private companion object {
        val PADDING = intArrayOf(
            0x28, 0xBF, 0x4E, 0x5E, 0x4E, 0x75, 0x8A, 0x41, 0x64, 0x00, 0x4E, 0x56, 0xFF, 0xFA, 0x01, 0x08,
            0x2E, 0x2E, 0x00, 0xB6, 0xD0, 0x68, 0x3E, 0x80, 0x2F, 0x0C, 0xA9, 0xFE, 0x64, 0x53, 0x69, 0x7A,
        ).map(Int::toByte).toByteArray()
    }
}
