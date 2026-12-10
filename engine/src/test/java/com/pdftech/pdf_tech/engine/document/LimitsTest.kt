package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Les plafonds d'un outil sur un document (R-13, D-060, décision 3), et ce que la structure d'un fichier en refuse. */
class LimitsTest {

    /** Un plafond refuse ce qui le dépasse, pas ce qui l'atteint. */
    @Test
    fun `a ceiling refuses only what exceeds it`() {
        val limit = Limit(LimitKind.PAGES, 10)

        assertThat(limit.refusal(10)).isNull()
        assertThat(limit.refusal(11)).isEqualTo(Refusal.TooLarge(LimitKind.PAGES, 10))
    }

    @Test
    fun `a ceiling of nothing, or an encrypted ceiling above that of any file, is a programming error`() {
        assertThrows<IllegalArgumentException> { Limit(LimitKind.OBJECTS, 0) }
        assertThrows<IllegalArgumentException> { limits(inputBytes = 100, encryptedInputBytes = 101) }
    }

    /** Un chiffré trop grand et trop d'objets : les deux refus à la fois, le chiffrement d'abord. */
    @Test
    fun `the structure refuses an encrypted file too large and too many objects at once`() {
        val encrypted = file(trailer = "/Encrypt 9 0 R")

        val refusals = limits(encryptedInputBytes = encrypted.size - 1L, objects = 1).refusalsOf(encrypted)

        assertThat(refusals).containsExactly(
            Refusal.TooLarge(LimitKind.ENCRYPTED_INPUT_BYTES, encrypted.size - 1L),
            Refusal.TooLarge(LimitKind.OBJECTS, 1),
        ).inOrder()
    }

    /** Le même fichier, en clair : son poids passe le plafond d'un chiffré sans rien faire refuser. */
    @Test
    fun `a clear file is not held to the ceiling of an encrypted one`() {
        val clear = file(trailer = "")

        assertThat(limits(encryptedInputBytes = clear.size - 1L).refusalsOf(clear)).isEmpty()
    }

    /**
     * Une chaîne cassée ne dit pas le chiffrement : il se cherche alors dans tout le fichier, comme le fait
     * [DocumentFacts], un refus de trop plutôt qu'un chiffré lu en clair.
     */
    @Test
    fun `a broken chain looks for the encryption in the whole file`() {
        val broken = file(trailer = "/Prev 3 /Encrypt 9 0 R")

        assertThat(limits(encryptedInputBytes = broken.size - 1L).refusalsOf(broken))
            .containsExactly(Refusal.TooLarge(LimitKind.ENCRYPTED_INPUT_BYTES, broken.size - 1L))
    }

    /**
     * Trop de pages : refusé avec ce que la garde refuse, après ses motifs (R-11), ou seul si elle permet ; le verdict
     * de la garde tel quel sinon.
     */
    @Test
    fun `the pages are refused with what the guard refuses`() {
        val limits = limits(pages = 10)
        val refused = Verdict.Refused(listOf(Refusal.PasswordRequired))
        val allowed = Verdict.Allowed(SaveMode.FULL, PlanTerms())
        val tooMany = Refusal.TooLarge(LimitKind.PAGES, 10)

        assertThat(limits.withPages(refused, 11)).isEqualTo(Verdict.Refused(listOf(Refusal.PasswordRequired, tooMany)))
        assertThat(limits.withPages(allowed, 11)).isEqualTo(Verdict.Refused(listOf(tooMany)))
        assertThat(limits.withPages(allowed, 10)).isSameInstanceAs(allowed)
        assertThat(limits.withPages(refused, 10)).isSameInstanceAs(refused)
    }

    private fun limits(inputBytes: Long = BIG, encryptedInputBytes: Long = BIG, objects: Long = BIG, pages: Long = BIG) =
        ToolLimits(inputBytes, encryptedInputBytes, objects, pages, revisionBytes = BIG)

    private fun ToolLimits.refusalsOf(bytes: ByteArray) = refusalsOfStructure(ArrayBytes(bytes), checkpoint = {})

    /** Un PDF d'un objet, à table classique, dont le trailer porte [trailer]. */
    private fun file(trailer: String): ByteArray {
        val body = "%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n"
        val table = "xref\n0 2\n0000000000 65535 f \n0000000009 00000 n \ntrailer\n<< /Size 2 /Root 1 0 R $trailer >>\n"
        return "$body${table}startxref\n${body.length}\n%%EOF\n".toByteArray(Charsets.ISO_8859_1)
    }

    private companion object {
        const val BIG = 1L shl 40
    }
}
