package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.math.BigInteger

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

    /**
     * Le tas (D-061, E3.5) : à la référence et au-dessus, les mêmes plafonds ; en dessous, chacun de ceux que porte le
     * tas, multiplié par (tas − R) / (référence − R) et arrondi vers le bas ; la mémoire de travail, que borne le
     * disque, inchangée.
     */
    @Test
    fun `the ceilings follow the heap below the reference only`() {
        val reference = Limits.ROTATE
        for (heapMiB in listOf(192L, 256L, 512L)) {
            assertThat(reference.forHeap(heapMiB * MIB)).isSameInstanceAs(reference)
        }
        val whole = Limits.REFERENCE_HEAP_BYTES - Limits.HEAP_RESERVE_BYTES
        for (heapMiB in listOf(64L, 96L, 128L, 191L)) {
            val lowered = reference.forHeap(heapMiB * MIB)
            val share = heapMiB * MIB - Limits.HEAP_RESERVE_BYTES
            val expected = reference.heapBound.map { it.kind to it.ceiling * share / whole }

            assertThat(lowered.heapBound.map { it.kind to it.ceiling }).isEqualTo(expected)
            assertThat(lowered.working).isSameInstanceAs(reference.working)
        }
        assertThat(reference.forHeap(Limits.REFERENCE_HEAP_BYTES - 1).objects.ceiling)
            .isEqualTo(reference.objects.ceiling - 1)
    }

    /**
     * La réserve éprouvée contre les besoins mesurés au lest (D-061, E3.5) : le plus haut de l'API 34 et du S9, au quart, à
     * la moitié et au plafond. La droite de chaque plafond lié au tas passe au-dessus de chacun de ses points. L'entrée et
     * les pages n'ont qu'un point, au plafond : leur besoin, presque tout fixe, ne monte pas au-delà. Abaissé avec son
     * plafond, chaque besoin tient dans la moitié de tout tas, du plus petit qu'Android laisse à une appli jusqu'à la
     * référence. Un document au plafond de deux d'entre eux reste sous la somme de leurs droites : il tient dans le tas.
     */
    @Test
    fun `each measured need, lowered with its ceiling, keeps the margin of two on every heap`() {
        for (need in MEASURED) {
            for ((value, mib) in need.points) {
                assertWithMessage("${need.kind} à $value").that(need.mib(value)).isAtLeast(mib.toDouble())
            }
            for (heapMiB in SMALLEST_HEAP_MIB..Limits.REFERENCE_HEAP_BYTES / MIB) {
                val ceiling = Limits.ROTATE.forHeap(heapMiB * MIB).heapBound.single { it.kind == need.kind }.ceiling
                assertWithMessage("${need.kind} sur $heapMiB Mio").that(2 * need.mib(ceiling)).isAtMost(heapMiB.toDouble())
            }
        }
        val lines = MEASURED.associateBy { it.kind }
        val atCeiling = Limits.ROTATE.heapBound.associate { it.kind to it.ceiling }
        for ((kinds, mib) in COMBINED) {
            val sum = kinds.sumOf { lines.getValue(it).mib(atCeiling.getValue(it)) }
            assertWithMessage("$kinds").that(sum).isAtLeast(mib.toDouble())
        }
    }

    /** Sous la réserve, chaque plafond tombe à 1 : tout est refusé, rien ne plante. Sans dépasser un `Long`. */
    @Test
    fun `a heap under the reserve keeps ceilings of one, and huge ceilings do not overflow`() {
        val tiny = Limits.ROTATE.forHeap(Limits.HEAP_RESERVE_BYTES)
        val huge = limits(inputBytes = Long.MAX_VALUE, encryptedInputBytes = Long.MAX_VALUE).forHeap(96 * MIB)
        val share = 96 * MIB - Limits.HEAP_RESERVE_BYTES
        val whole = Limits.REFERENCE_HEAP_BYTES - Limits.HEAP_RESERVE_BYTES

        assertThat(tiny.heapBound.map { it.ceiling }.toSet()).containsExactly(1L)
        assertThat(huge.inputBytes.ceiling).isEqualTo(
            (BigInteger.valueOf(Long.MAX_VALUE) * BigInteger.valueOf(share) / BigInteger.valueOf(whole)).toLong(),
        )
    }

    /**
     * La copie réécrite d'une session (D-062, B.5.3, point 7) : au plus trois fois le plafond d'entrée, dérivé de lui,
     * donc porté par le tas et par la lecture sans flux ; sans dépasser un `Long`.
     */
    @Test
    fun `the rewritten copy is bounded by three times the input ceiling, which carries it`() {
        val reference = Limits.ROTATE
        for (lowered in listOf(reference, reference.forHeap(96 * MIB), reference.withoutStreams())) {
            assertThat(lowered.rewrittenBytes.kind).isEqualTo(LimitKind.REWRITTEN_BYTES)
            assertThat(lowered.rewrittenBytes.ceiling).isEqualTo(3 * lowered.inputBytes.ceiling)
        }
        val huge = limits(inputBytes = Long.MAX_VALUE, encryptedInputBytes = Long.MAX_VALUE)

        assertThat(huge.rewrittenBytes.ceiling).isEqualTo(Long.MAX_VALUE)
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

    /** Le besoin en tas mesuré sous un plafond : ses [points] (valeur, Mio), et sa droite, [fixedMiB] + [mibPerUnit] par [unit]. */
    private class MeasuredNeed(
        val kind: LimitKind,
        val unit: Long,
        val fixedMiB: Double,
        val mibPerUnit: Double,
        vararg val points: Pair<Long, Int>,
    ) {
        fun mib(value: Long) = fixedMiB + mibPerUnit * value / unit
    }

    private companion object {
        const val BIG = 1L shl 40
        const val PAGE = 4_096L
        const val MIB = 1L shl 20

        /** Le plus petit tas qu'Android 8 laisse à une appli : 32 Mo, petit écran en ldpi ou mdpi (CDD 8.0, § 3.7). */
        const val SMALLEST_HEAP_MIB = 32L

        /** Les besoins du lest (E3.5), le pire des formes de chaque plafond : les objets en flux, par ajout. */
        val MEASURED = listOf(
            MeasuredNeed(LimitKind.INPUT_BYTES, MIB, 16.0, 0.0, 200 * MIB to 16),
            MeasuredNeed(LimitKind.ENCRYPTED_INPUT_BYTES, MIB, 12.0, 2.0, 8 * MIB to 28, 16 * MIB to 44, 32 * MIB to 76),
            MeasuredNeed(LimitKind.OBJECTS, 1_000, 8.0, 0.54, 37_500L to 28, 75_000L to 48, 150_000L to 88),
            MeasuredNeed(LimitKind.PAGES, 1, 12.0, 0.0, 10_000L to 12),
            MeasuredNeed(LimitKind.REVISION_BYTES, MIB, 4.0, 3.34, 6 * MIB to 24, 12 * MIB to 44, 24 * MIB to 84),
        )

        /** Les documents au plafond de deux à la fois, et leur besoin mesuré. */
        val COMBINED = listOf(
            listOf(LimitKind.OBJECTS, LimitKind.ENCRYPTED_INPUT_BYTES) to 100,
            listOf(LimitKind.OBJECTS, LimitKind.REVISION_BYTES) to 136,
        )

        /** Des entrées libres bien au-delà de ce qu'un plafond d'un octet par octet laisse à un petit fichier. */
        const val BOMB_ROWS = 1_000_000
    }
}
