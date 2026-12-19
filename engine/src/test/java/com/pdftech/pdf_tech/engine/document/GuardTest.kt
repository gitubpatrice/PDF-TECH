package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.AllowedChanges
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
 * (`GuardOracleTest`) ; ici, en plus, ce qu'aucun d'eux ne combine : tous les refus d'un coup, un `P` hors norme, un
 * verrou de signature plus strict qu'une certification.
 */
class GuardTest {
    @Test
    fun `an unprotected document is rewritten for every kind, alone or together, with nothing to accept`() {
        for (kind in ModificationKind.entries) {
            assertThat(Guard.judge(facts(), only(kind))).isEqualTo(Verdict.Allowed(SaveMode.FULL, PlanTerms()))
        }
        assertThat(Guard.judge(facts(), Modification(ModificationKind.entries.toSet(), setOf("champ"))))
            .isEqualTo(Verdict.Allowed(SaveMode.FULL, PlanTerms()))
    }

    @Test
    fun `opened by its user, a document refuses a kind that none of its rights permits, naming the most direct`() {
        val noAssembly = facts(encryption = byUser(DocumentRight.entries.toSet() - DocumentRight.MODIFY_ASSEMBLY))
        assertThat(Guard.judge(noAssembly, only(ROTATE)))
            .isEqualTo(Verdict.Refused(listOf(Refusal.RightDenied(DocumentRight.MODIFY_ASSEMBLY))))
        assertThat(Guard.judge(noAssembly, only(DRAW))).isInstanceOf(Verdict.Allowed::class.java)

        val annotateOnly = facts(encryption = byUser(setOf(DocumentRight.MODIFY_ANNOTATION)))
        assertThat(Guard.judge(annotateOnly, Modification(setOf(FILL), setOf("champ"))))
            .isInstanceOf(Verdict.Allowed::class.java)
        val nothing = facts(encryption = byUser(emptySet()))
        assertThat(Guard.judge(nothing, Modification(setOf(FILL), setOf("champ"))))
            .isEqualTo(Verdict.Refused(listOf(Refusal.RightDenied(DocumentRight.MODIFY_FORM))))
        assertThat(Guard.judge(nothing, only(METADATA)))
            .isEqualTo(Verdict.Refused(listOf(Refusal.RightDenied(DocumentRight.MODIFY_OTHER))))
    }

    @Test
    fun `several kinds refuse each missing right once, in the order of the kinds`() {
        val nothing = facts(encryption = byUser(emptySet()))
        assertThat(Guard.judge(nothing, Modification(setOf(DRAW, ROTATE, METADATA, ANNOTATE)))).isEqualTo(
            Verdict.Refused(
                listOf(
                    Refusal.RightDenied(DocumentRight.MODIFY_ANNOTATION),
                    Refusal.RightDenied(DocumentRight.MODIFY_OTHER),
                    Refusal.RightDenied(DocumentRight.MODIFY_ASSEMBLY),
                ),
            ),
        )
        val annotateOnly = facts(encryption = byUser(setOf(DocumentRight.MODIFY_ANNOTATION)))
        assertThat(Guard.judge(annotateOnly, Modification(setOf(ANNOTATE, FILL, METADATA), setOf("champ"))))
            .isEqualTo(Verdict.Refused(listOf(Refusal.RightDenied(DocumentRight.MODIFY_OTHER))))
    }

    @Test
    fun `opened by its owner, a document grants every right`() {
        val owner = facts(encryption = byOwner(userPassword = Password("u"), userRights = emptySet()))
        for (kind in ModificationKind.entries) {
            assertThat(Guard.judge(owner, only(kind))).isInstanceOf(Verdict.Allowed::class.java)
        }
    }

    @Test
    fun `a certification or a signature lock permits filling at P 2, also annotating at P 3, nothing otherwise`() {
        val permitted = mapOf(
            1 to emptySet(),
            2 to setOf(FILL),
            3 to setOf(FILL, ANNOTATE),
            0 to emptySet(),
            4 to emptySet(),
        )
        for ((p, kinds) in permitted) {
            val allowed = Guard.allowedChanges(p)
            val byCertification = facts(signing(certification = p))
            val byLock = facts(signing(count = 1, signatureLock = p))
            for (kind in ModificationKind.entries) {
                if (kind in kinds) {
                    assertThat(Guard.judge(byCertification, only(kind))).isInstanceOf(Verdict.Allowed::class.java)
                    assertThat(Guard.judge(byLock, only(kind))).isInstanceOf(Verdict.Allowed::class.java)
                } else {
                    assertThat(Guard.judge(byCertification, only(kind)))
                        .isEqualTo(Verdict.Refused(listOf(Refusal.Certified(allowed))))
                    assertThat(Guard.judge(byLock, only(kind)))
                        .isEqualTo(Verdict.Refused(listOf(Refusal.SignatureLocked(allowed))))
                }
            }
        }
        assertThat(Guard.allowedChanges(0)).isEqualTo(AllowedChanges.NONE)
        assertThat(Guard.allowedChanges(4)).isEqualTo(AllowedChanges.NONE)
    }

    @Test
    fun `a certification refuses a save of several kinds once, if one of them is out of its bounds`() {
        val formFilling = facts(signing(count = 1, certification = 2))
        assertThat(Guard.judge(formFilling, Modification(setOf(FILL, ANNOTATE, METADATA), setOf("champ"))))
            .isEqualTo(Verdict.Refused(listOf(Refusal.Certified(AllowedChanges.FORM_FILLING))))
        val annotations = facts(signing(count = 1, certification = 3))
        assertThat(Guard.judge(annotations, Modification(setOf(FILL, ANNOTATE), setOf("champ"))))
            .isInstanceOf(Verdict.Allowed::class.java)
    }

    @Test
    fun `every written field that a signature locks is refused, by name, in order`() {
        val locked = facts(signing(count = 1, locks = listOf(FieldLock.Include(setOf("c", "a")))))
        assertThat(Guard.judge(locked, Modification(setOf(FILL), setOf("c", "b", "a"))))
            .isEqualTo(Verdict.Refused(listOf(Refusal.LockedField("a"), Refusal.LockedField("c"))))
        assertThat(Guard.judge(locked, Modification(setOf(FILL), setOf("b")))).isInstanceOf(Verdict.Allowed::class.java)
    }

    @Test
    fun `every refusal comes at once, in the order of D-049`() {
        val everything = facts(
            signing(count = 1, certification = 1, signatureLock = 2, locks = listOf(FieldLock.All)),
            encryption = byUser(emptySet(), writable = false),
            structureSound = false,
        )
        assertThat(Guard.judge(everything, Modification(setOf(FILL, ROTATE), setOf("champ")))).isEqualTo(
            Verdict.Refused(
                listOf(
                    Refusal.UnknownEncryption,
                    Refusal.RightDenied(DocumentRight.MODIFY_FORM),
                    Refusal.RightDenied(DocumentRight.MODIFY_ASSEMBLY),
                    Refusal.Certified(AllowedChanges.NONE),
                    Refusal.SignatureLocked(AllowedChanges.FORM_FILLING),
                    Refusal.LockedField("champ"),
                    Refusal.RepairNeedsBothPasswords,
                ),
            ),
        )
    }

    /** Ni un ajout, ni une réécriture ne le garderaient tel qu'il est chiffré, quel que soit le mot de passe. */
    @Test
    fun `an encryption that PdfBox does not write as it reads it is refused, whoever opened the document`() {
        assertThat(Guard.judge(facts(encryption = byUser(DocumentRight.entries.toSet(), writable = false)), only(DRAW)))
            .isEqualTo(Verdict.Refused(listOf(Refusal.UnknownEncryption)))
    }

    @Test
    fun `a structure to repair is rewritten, losing the signature and the usage rights, unless it cannot be`() {
        assertThat(Guard.judge(facts(structureSound = false), only(DRAW)))
            .isEqualTo(Verdict.Allowed(SaveMode.FULL, PlanTerms()))
        for (signing in listOf(signing(1, usageRights = true), signing(certification = 3, usageRights = true))) {
            assertThat(Guard.judge(facts(signing, structureSound = false), only(FILL))).isEqualTo(
                Verdict.Allowed(
                    SaveMode.FULL,
                    PlanTerms(consequences = setOf(Consequence.SignatureLost, Consequence.UsageRightsLost)),
                ),
            )
        }
        assertThat(Guard.judge(facts(appendOnly(), structureSound = false), only(DRAW)))
            .isEqualTo(Verdict.Allowed(SaveMode.FULL, PlanTerms()))
        val bothPasswords = byOwner(userPassword = Password("u"))
        assertThat(Guard.judge(facts(encryption = bothPasswords, structureSound = false), only(DRAW)))
            .isEqualTo(Verdict.Allowed(SaveMode.FULL, PlanTerms()))
        val ownerOnly = facts(encryption = byOwner(userPassword = null), structureSound = false)
        assertThat(Guard.judge(ownerOnly, only(DRAW)))
            .isEqualTo(Verdict.Refused(listOf(Refusal.RepairNeedsBothPasswords)))
        // Les deux connus, mais que le rechiffrement ne garderait pas : aucun mot de passe n'y peut rien, l'écran le dit.
        val notKept = facts(encryption = byOwner(userPassword = Password("u"), kept = false), structureSound = false)
        assertThat(Guard.judge(notKept, only(DRAW)))
            .isEqualTo(Verdict.Refused(listOf(Refusal.RepairCannotKeepPasswords)))
    }

    @Test
    fun `a signed document is appended to, keeping its signed revision, whether a field or a certification signs it`() {
        val appended = Verdict.Allowed(SaveMode.INCREMENTAL, PlanTerms(notices = setOf(Notice.SignedRevisionKept)))
        for (signing in listOf(signing(count = 1), signing(certification = 2))) {
            assertThat(Guard.judge(facts(signing), Modification(setOf(FILL), setOf("champ")))).isEqualTo(appended)
        }
        val signedAndEncrypted = facts(signing(count = 1), encryption = byUser(DocumentRight.entries.toSet()))
        assertThat(Guard.judge(signedAndEncrypted, only(DRAW))).isEqualTo(appended)
        assertThat(Guard.judge(facts(signing(count = 1, usageRights = true)), only(DRAW))).isEqualTo(
            Verdict.Allowed(
                SaveMode.INCREMENTAL,
                PlanTerms(setOf(Consequence.UsageRightsLost), setOf(Notice.SignedRevisionKept)),
            ),
        )
    }

    @Test
    fun `an unsigned document, append only or not rewritable, is appended to, keeping its history`() {
        val kept = Verdict.Allowed(SaveMode.INCREMENTAL, PlanTerms(consequences = setOf(Consequence.HistoryKept)))
        assertThat(Guard.judge(facts(appendOnly()), only(DRAW))).isEqualTo(kept)
        assertThat(Guard.judge(facts(encryption = byUser(DocumentRight.entries.toSet())), only(DRAW))).isEqualTo(kept)
        assertThat(Guard.judge(facts(encryption = byOwner(userPassword = null)), only(DRAW))).isEqualTo(kept)
        assertThat(Guard.judge(facts(encryption = byOwner(userPassword = Password("u"))), only(DRAW)))
            .isEqualTo(Verdict.Allowed(SaveMode.FULL, PlanTerms()))
        val withRights = facts(signing(usageRights = true), encryption = byOwner(userPassword = null))
        assertThat(Guard.judge(withRights, only(DRAW))).isEqualTo(
            Verdict.Allowed(
                SaveMode.INCREMENTAL,
                PlanTerms(consequences = setOf(Consequence.HistoryKept, Consequence.UsageRightsLost)),
            ),
        )
    }

    @Test
    fun `usage rights alone are lost by the rewrite, and said`() {
        assertThat(Guard.judge(facts(signing(usageRights = true)), only(ANNOTATE))).isEqualTo(
            Verdict.Allowed(SaveMode.FULL, PlanTerms(consequences = setOf(Consequence.UsageRightsLost))),
        )
    }

    @Test
    fun `a modification has a kind, and only a filling writes fields`() {
        assertThrows<IllegalArgumentException> { Modification(emptySet()) }
        assertThrows<IllegalArgumentException> { Modification(setOf(ROTATE, ANNOTATE), setOf("champ")) }
    }

    private fun only(kind: ModificationKind) = Modification(setOf(kind))

    private fun facts(
        signatures: SignatureFacts = signing(),
        encryption: EncryptionFacts? = null,
        structureSound: Boolean = true,
    ) = DocumentFacts(
        pages = 1,
        pageTreeRegular = true,
        encryption = encryption,
        signatures = signatures,
        structureSound = structureSound,
    )

    private fun signing(
        count: Int = 0,
        certification: Int? = null,
        signatureLock: Int? = null,
        locks: List<FieldLock> = emptyList(),
        usageRights: Boolean = false,
    ) = SignatureFacts(count, certification, signatureLock, locks, usageRights, appendOnly = count > 0)

    /** « Ajouts seulement » sans signature : ce que laisse un outil qui retire les signatures sans le drapeau. */
    private fun appendOnly() = SignatureFacts(0, null, null, emptyList(), usageRights = false, appendOnly = true)

    private fun byUser(granted: Set<DocumentRight>, writable: Boolean = true) = EncryptionFacts(
        revision = 6,
        userRights = Rights(granted),
        openedAsOwner = false,
        userPassword = null,
        reencryption = null,
        writable = writable,
    )

    /** Ouvert par le propriétaire ; rechiffrable si [userPassword] est retrouvé, et que le rechiffrement le garde. */
    private fun byOwner(
        userPassword: Password?,
        userRights: Set<DocumentRight> = DocumentRight.entries.toSet(),
        kept: Boolean = true,
    ) = EncryptionFacts(
        revision = 6,
        userRights = Rights(userRights),
        openedAsOwner = true,
        userPassword = userPassword,
        reencryption = userPassword?.takeIf { kept }
            ?.let { checkNotNull(Reencryption.of(Password("o"), it, Rights(userRights), revision = 6)) },
        writable = true,
    )
}
