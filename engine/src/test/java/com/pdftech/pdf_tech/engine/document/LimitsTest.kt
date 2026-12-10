package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Les plafonds d'un outil sur un document (R-13, D-060, décisions 3 et 4), ce que la phase d'avant PdfBox en refuse, et
 * le plafond de la mémoire de travail qu'elle donne au document admis.
 */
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
        assertThrows<IllegalArgumentException> { WorkingLimit(perInputByte = 0, baseBytes = 1) }
        assertThrows<IllegalArgumentException> { WorkingLimit(perInputByte = 1, baseBytes = 0) }
    }

    /**
     * La mémoire de travail : `k` octets par octet du fichier, plus `c`, plus une page de 4 Kio par flux ; ses flux, au
     * plus ses entrées de type 1 et un par 32 octets du fichier, ceux-ci seuls quand la passe ne les a pas comptés.
     */
    @Test
    fun `the working ceiling grows with the size and the streams of a document`() {
        val working = WorkingLimit(perInputByte = 2, baseBytes = 100)

        assertThat(working.of(inputBytes = 320, filed = 5).ceiling).isEqualTo(2 * 320 + 100 + 5 * PAGE)
        assertThat(working.of(inputBytes = 320, filed = 50).ceiling).isEqualTo(2 * 320 + 100 + 10 * PAGE)
        assertThat(working.of(inputBytes = 320, filed = null).ceiling).isEqualTo(2 * 320 + 100 + 10 * PAGE)
        assertThat(working.of(inputBytes = 320, filed = 5).kind).isEqualTo(LimitKind.WORKING_BYTES)
        assertThat(WorkingLimit(Long.MAX_VALUE, 1).of(inputBytes = 2, filed = 0).ceiling).isEqualTo(Long.MAX_VALUE)
    }

    /**
     * `MemoryUsageSetting` relève à la mémoire principale un plafond plus petit : chaque bloc de production la garde à
     * un petit document.
     */
    @Test
    fun `the production working memory keeps the main memory of PdfBox`() {
        assertThat(Limits.ROTATE.working.baseBytes).isAtLeast(PdfMemory.MAIN_MEMORY_BYTES)
    }

    /** Admis, un document reçoit le plafond de sa mémoire de travail, ses flux comptés par la passe. */
    @Test
    fun `an admitted document is given the ceiling of its working memory`() {
        val clear = file(trailer = "")
        val limits = limits()

        val admission = limits.admission(ArrayBytes(clear), checkpoint = {})

        val working = (admission as Admission.Admitted).working
        assertThat(working.ceiling).isEqualTo(limits.working.of(clear.size.toLong(), filed = 1).ceiling)
    }

    /** Une copie plus grande que son plafond est refusée sur sa taille, seule : sa structure n'est pas lue. */
    @Test
    fun `a file over its size is refused for it alone`() {
        val encrypted = file(trailer = "/Encrypt 9 0 R")
        val ceiling = encrypted.size - 1L

        val limits = limits(inputBytes = ceiling, encryptedInputBytes = ceiling, objects = 1)

        val admission = limits.admission(ArrayBytes(encrypted), checkpoint = {})

        assertThat(admission).isEqualTo(Admission.Refused(listOf(Refusal.TooLarge(LimitKind.INPUT_BYTES, ceiling))))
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
     * Un flux d'entrées libres qui se décode au-delà du plus grand plafond que le document pourrait avoir (ses flux
     * comptés au plafond d'objets) : PdfBox le dépasserait quelle que soit la place. Refusé avant PdfBox, ce plafond-là
     * dit, avec les autres refus de la phase (D-060, décision 4).
     */
    @Test
    fun `a cross-reference stream that decodes beyond any working ceiling is refused with the others`() {
        val bomb = freeEntries(rows = BOMB_ROWS, entries = "/Encrypt 9 0 R")
        val limits = limits(encryptedInputBytes = bomb.size - 1L, objects = 3, working = WorkingLimit(1, 1))
        val largest = limits.working.of(bomb.size.toLong(), filed = 3)

        assertThat(limits.refusalsOf(bomb)).containsExactly(
            Refusal.TooLarge(LimitKind.ENCRYPTED_INPUT_BYTES, bomb.size - 1L),
            largest.exceeded,
        ).inOrder()
        assertThat(limits(working = WorkingLimit(BOMB_ROWS.toLong(), 1)).refusalsOf(bomb)).isEmpty()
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

    private fun limits(
        inputBytes: Long = BIG,
        encryptedInputBytes: Long = BIG,
        objects: Long = BIG,
        pages: Long = BIG,
        working: WorkingLimit = WorkingLimit(perInputByte = BIG, baseBytes = BIG),
    ) = ToolLimits(inputBytes, encryptedInputBytes, objects, pages, revisionBytes = BIG, working)

    /** Les refus de la phase d'avant PdfBox ; aucun si elle admet le document. */
    private fun ToolLimits.refusalsOf(bytes: ByteArray): List<Refusal.TooLarge> =
        (admission(ArrayBytes(bytes), checkpoint = {}) as? Admission.Refused)?.reasons.orEmpty()

    /** Un PDF d'un objet, à table classique, dont le trailer porte [trailer]. */
    private fun file(trailer: String): ByteArray {
        val body = "%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n"
        val table = "xref\n0 2\n0000000000 65535 f \n0000000009 00000 n \ntrailer\n<< /Size 2 /Root 1 0 R $trailer >>\n"
        return "$body${table}startxref\n${body.length}\n%%EOF\n".toByteArray(Charsets.ISO_8859_1)
    }

    /**
     * Un PDF dont le flux de références porte [rows] entrées libres d'un octet, des zéros que le Flate réduit à presque
     * rien, et [entries] dans son dictionnaire.
     */
    private fun freeEntries(rows: Int, entries: String): ByteArray {
        val body = "%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n"
        val data = deflated(ByteArray(rows))
        val head = "2 0 obj\n<< /Type /XRef /Size 3 /Index [0 $rows] /W [1 0 0] /Root 1 0 R /Filter /FlateDecode " +
            "/Length ${data.size} $entries >>\nstream\n"
        val tail = "\nendstream\nendobj\nstartxref\n${body.length}\n%%EOF\n"
        return latin1(body + head) + data + latin1(tail)
    }

    private fun latin1(text: String) = text.toByteArray(Charsets.ISO_8859_1)

    private companion object {
        const val BIG = 1L shl 40
        const val PAGE = 4_096L

        /** Des entrées libres bien au-delà de ce qu'un plafond d'un octet par octet laisse à un petit fichier. */
        const val BOMB_ROWS = 1_000_000
    }
}
