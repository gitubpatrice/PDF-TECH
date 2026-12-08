package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.CertificationLevel
import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.DocumentRight
import com.pdftech.pdf_tech.engine.contract.Notice
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.ModificationKind.ANNOTATE
import com.pdftech.pdf_tech.engine.document.ModificationKind.DRAW
import com.pdftech.pdf_tech.engine.document.ModificationKind.FILL
import com.pdftech.pdf_tech.engine.document.ModificationKind.METADATA
import com.pdftech.pdf_tech.engine.document.ModificationKind.ROTATE
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * La garde, branche par branche, sur des faits fabriqués. Les fichiers de P6 la confrontent à l'oracle écrit à part
 * (`GuardOracleTest`) ; ici, ce qu'aucun d'eux ne combine : plusieurs refus à la fois, un `P` hors norme, une
 * signature sans champ signé.
 */
class GuardTest {
    @Test
    fun `an unprotected document is rewritten for every kind, with nothing to accept`() {
        for (kind in ModificationKind.entries) {
            assertThat(Guard.judge(facts(), Modification(kind))).isEqualTo(Verdict.Allowed(SaveMode.FULL, PlanTerms()))
        }
    }

    @Test
    fun `opened by its user, a document refuses a kind that none of its rights permits, naming the most direct`() {
        val noAssembly = facts(encryption = byUser(DocumentRight.entries.toSet() - DocumentRight.MODIFY_ASSEMBLY))
        assertThat(Guard.judge(noAssembly, Modification(ROTATE)))
            .isEqualTo(Verdict.Refused(listOf(Refusal.RightDenied(DocumentRight.MODIFY_ASSEMBLY))))
        assertThat(Guard.judge(noAssembly, Modification(DRAW))).isInstanceOf(Verdict.Allowed::class.java)

        val annotateOnly = facts(encryption = byUser(setOf(DocumentRight.MODIFY_ANNOTATION)))
        assertThat(Guard.judge(annotateOnly, Modification(FILL, setOf("champ")))).isInstanceOf(Verdict.Allowed::class.java)
        val nothing = facts(encryption = byUser(emptySet()))
        assertThat(Guard.judge(nothing, Modification(FILL, setOf("champ"))))
            .isEqualTo(Verdict.Refused(listOf(Refusal.RightDenied(DocumentRight.MODIFY_FORM))))
        assertThat(Guard.judge(nothing, Modification(METADATA)))
            .isEqualTo(Verdict.Refused(listOf(Refusal.RightDenied(DocumentRight.MODIFY_OTHER))))
    }

    @Test
    fun `opened by its owner, a document grants every right`() {
        val owner = facts(encryption = byOwner(userPassword = Password("u"), userRights = emptySet()))
        for (kind in ModificationKind.entries) {
            assertThat(Guard.judge(owner, Modification(kind))).isInstanceOf(Verdict.Allowed::class.java)
        }
    }

    @Test
    fun `a certification permits filling at P 2, also annotating at P 3, nothing at P 1 or outside the norm`() {
        val permitted = mapOf(
            1 to emptySet(),
            2 to setOf(FILL),
            3 to setOf(FILL, ANNOTATE),
            0 to emptySet(),
            4 to emptySet(),
        )
        for ((p, kinds) in permitted) {
            for (kind in ModificationKind.entries) {
                val verdict = Guard.judge(facts(signing(certification = p)), Modification(kind))
                if (kind in kinds) {
                    assertThat(verdict).isInstanceOf(Verdict.Allowed::class.java)
                } else {
                    assertThat(verdict).isEqualTo(Verdict.Refused(listOf(Refusal.Certified(Guard.certificationLevel(p)))))
                }
            }
        }
        assertThat(Guard.certificationLevel(0)).isEqualTo(CertificationLevel.NO_CHANGES)
        assertThat(Guard.certificationLevel(4)).isEqualTo(CertificationLevel.NO_CHANGES)
    }

    @Test
    fun `every written field that a signature locks is refused, by name, in order`() {
        val locked = facts(signing(count = 1, locks = listOf(FieldLock.Include(setOf("c", "a")))))
        assertThat(Guard.judge(locked, Modification(FILL, setOf("c", "b", "a"))))
            .isEqualTo(Verdict.Refused(listOf(Refusal.LockedField("a"), Refusal.LockedField("c"))))
        assertThat(Guard.judge(locked, Modification(FILL, setOf("b")))).isInstanceOf(Verdict.Allowed::class.java)
    }

    @Test
    fun `every refusal comes at once, in the order of D-049`() {
        val everything = facts(
            signing(count = 1, certification = 1, locks = listOf(FieldLock.All)),
            encryption = byUser(emptySet()),
            structureSound = false,
        )
        assertThat(Guard.judge(everything, Modification(FILL, setOf("champ")))).isEqualTo(
            Verdict.Refused(
                listOf(
                    Refusal.RightDenied(DocumentRight.MODIFY_FORM),
                    Refusal.Certified(CertificationLevel.NO_CHANGES),
                    Refusal.LockedField("champ"),
                    Refusal.RepairNeedsOwnerPassword,
                ),
            ),
        )
    }

    @Test
    fun `a structure to repair is rewritten, losing the signature and the usage rights, unless it cannot be`() {
        assertThat(Guard.judge(facts(structureSound = false), Modification(DRAW)))
            .isEqualTo(Verdict.Allowed(SaveMode.FULL, PlanTerms()))
        val signedWithUsageRights = facts(signing(count = 1, usageRights = true), structureSound = false)
        assertThat(Guard.judge(signedWithUsageRights, Modification(DRAW)))
            .isEqualTo(
                Verdict.Allowed(
                    SaveMode.FULL,
                    PlanTerms(consequences = setOf(Consequence.SignatureLost, Consequence.UsageRightsRemoved)),
                ),
            )
        val bothPasswords = byOwner(userPassword = Password("u"))
        assertThat(Guard.judge(facts(encryption = bothPasswords, structureSound = false), Modification(DRAW)))
            .isEqualTo(Verdict.Allowed(SaveMode.FULL, PlanTerms()))
        val ownerOnly = facts(encryption = byOwner(userPassword = null), structureSound = false)
        assertThat(Guard.judge(ownerOnly, Modification(DRAW)))
            .isEqualTo(Verdict.Refused(listOf(Refusal.RepairNeedsOwnerPassword)))
    }

    @Test
    fun `a signed document is appended to, whatever signs it`() {
        val appended = Verdict.Allowed(SaveMode.INCREMENTAL, PlanTerms(notices = setOf(Notice.SignedRevisionKept)))
        for (signing in listOf(signing(count = 1), signing(certification = 2), signing(appendOnly = true))) {
            assertThat(Guard.judge(facts(signing), Modification(FILL))).isEqualTo(appended)
        }
        val signedAndLocked = facts(signing(count = 1), encryption = byUser(DocumentRight.entries.toSet()))
        assertThat(Guard.judge(signedAndLocked, Modification(DRAW))).isEqualTo(appended)
    }

    @Test
    fun `an encrypted document without both passwords is appended to, keeping its history`() {
        val kept = Verdict.Allowed(SaveMode.INCREMENTAL, PlanTerms(consequences = setOf(Consequence.HistoryKept)))
        assertThat(Guard.judge(facts(encryption = byUser(DocumentRight.entries.toSet())), Modification(DRAW)))
            .isEqualTo(kept)
        assertThat(Guard.judge(facts(encryption = byOwner(userPassword = null)), Modification(DRAW))).isEqualTo(kept)
        assertThat(Guard.judge(facts(encryption = byOwner(userPassword = Password("u"))), Modification(DRAW)))
            .isEqualTo(Verdict.Allowed(SaveMode.FULL, PlanTerms()))
    }

    @Test
    fun `usage rights alone are removed by the rewrite, and said`() {
        assertThat(Guard.judge(facts(signing(usageRights = true)), Modification(ANNOTATE))).isEqualTo(
            Verdict.Allowed(SaveMode.FULL, PlanTerms(consequences = setOf(Consequence.UsageRightsRemoved))),
        )
    }

    @Test
    fun `only a filling writes fields`() {
        assertThrows<IllegalArgumentException> { Modification(ROTATE, setOf("champ")) }
    }

    private fun facts(
        signatures: SignatureFacts = signing(),
        encryption: EncryptionFacts? = null,
        structureSound: Boolean = true,
    ) = DocumentFacts(pages = 1, encryption = encryption, signatures = signatures, structureSound = structureSound)

    private fun signing(
        count: Int = 0,
        certification: Int? = null,
        locks: List<FieldLock> = emptyList(),
        usageRights: Boolean = false,
        appendOnly: Boolean = false,
    ) = SignatureFacts(
        signatures = count,
        certification = certification,
        locks = locks,
        usageRights = usageRights,
        appendOnly = appendOnly,
        hasPermissions = usageRights || certification != null,
    )

    private fun byUser(granted: Set<DocumentRight>) =
        EncryptionFacts(revision = 6, userRights = Rights(granted), openedAsOwner = false, userPassword = null)

    private fun byOwner(userPassword: Password?, userRights: Set<DocumentRight> = DocumentRight.entries.toSet()) =
        EncryptionFacts(revision = 6, userRights = Rights(userRights), openedAsOwner = true, userPassword = userPassword)
}
