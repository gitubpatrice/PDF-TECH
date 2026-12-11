package com.pdftech.pdf_tech.engine.write

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.document.DiskFullException
import com.pdftech.pdf_tech.engine.document.Limit
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.Opening
import com.pdftech.pdf_tech.engine.document.PdfMemory
import com.pdftech.pdf_tech.engine.document.SaveMode
import com.pdftech.pdf_tech.engine.document.TestLimits
import com.pdftech.pdf_tech.engine.document.TestOpenings
import com.pdftech.pdf_tech.engine.document.TooLargeException
import com.pdftech.pdf_tech.engine.document.Verdict
import com.pdftech.pdf_tech.engine.document.openedWithOwnerPassword
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * [SavePlan] exécute le mode que la garde a choisi (D-049, D-057) : une réécriture complète, droits d'usage retirés si
 * les termes les disent perdus, rechiffrée en AES-256 avec les deux mots de passe et les droits de l'utilisateur ; un
 * ajout qui commence par les octets mêmes de l'entrée, son chiffrement gardé, et qui ne fait écrire que ce que l'outil
 * annonce (D-060). Les documents sont ouverts par la vraie ouverture du moteur ; la modification tourne la première page
 * d'un quart de tour, et l'annonce.
 */
class SavePlanTest {

    @TempDir
    lateinit var folder: File

    @Test
    fun `a full save rewrites the document with its modification`() {
        val input = plain()

        val output = saved(input, SaveMode.FULL)

        assertThat(output.startsWith(input.readBytes())).isFalse()
        assertThat(String(output, Charsets.ISO_8859_1)).doesNotContain("/Prev")
        PDDocument.load(output).use { assertThat(it.getPage(0).rotation).isEqualTo(QUARTER) }
    }

    @Test
    fun `a full save removes the usage rights only when the terms lose them`() {
        val input = plain { catalog ->
            val permissions = COSDictionary().apply {
                setItem(UR3, COSDictionary())
                setItem(UR, COSDictionary())
                setInt(OTHER, 1)
            }
            catalog.setItem(COSName.PERMS, permissions)
        }
        val lost = PlanTerms(consequences = setOf(Consequence.UsageRightsLost))

        val removed = permissionsOf(saved(input, SaveMode.FULL, terms = lost))
        val kept = permissionsOf(saved(input, SaveMode.FULL))

        assertThat(removed?.keySet()).containsExactly(OTHER)
        assertThat(kept?.keySet()).containsExactly(UR3, UR, OTHER)
    }

    @Test
    fun `permissions left empty by the removal are removed too`() {
        val input = plain { catalog -> catalog.setItem(COSName.PERMS, COSDictionary().apply { setItem(UR3, COSDictionary()) }) }

        val output = saved(input, SaveMode.FULL, terms = PlanTerms(consequences = setOf(Consequence.UsageRightsLost)))

        assertThat(permissionsOf(output)).isNull()
    }

    /**
     * Ouvert par le propriétaire : la sortie s'ouvre comme l'entrée, par chacun des deux mots de passe, en AES-256, d'un
     * dictionnaire de chiffrement neuf, où rien de l'ancien ne reste.
     */
    @Test
    fun `a full save of an encrypted document re-encrypts it with both passwords and the users rights`() {
        val input = encrypted()
        PDDocument.load(input, OWNER).use { assertThat(it.encryption.cosObject.containsKey(LEFTOVER)).isTrue() }

        val output = saved(input, SaveMode.FULL, password = OWNER)

        PDDocument.load(output, USER).use { document ->
            assertThat(document.encryption.revision).isEqualTo(AES_256_REVISION)
            assertThat(document.encryption.cosObject.containsKey(LEFTOVER)).isFalse()
            assertThat(document.openedWithOwnerPassword).isFalse()
            assertThat(document.currentAccessPermission.canAssembleDocument()).isTrue()
            assertThat(document.currentAccessPermission.canModify()).isFalse()
            assertThat(document.currentAccessPermission.canPrint()).isTrue()
            assertThat(document.currentAccessPermission.canExtractContent()).isFalse()
            assertThat(document.getPage(0).rotation).isEqualTo(QUARTER)
        }
        PDDocument.load(output, OWNER).use { assertThat(it.openedWithOwnerPassword).isTrue() }
        assertThrows<InvalidPasswordException> { PDDocument.load(output).close() }
    }

    /** Ouvert par l'utilisateur, il ne se rechiffre pas : le réécrire en entier est une erreur de programmation. */
    @Test
    fun `a full save of an encrypted document that cannot be re-encrypted is a programming error`() {
        val input = encrypted()

        assertThrows<IllegalStateException> { saved(input, SaveMode.FULL, password = USER) }
    }

    @Test
    fun `an incremental save starts with the bytes of the input and adds the modification`() {
        val input = plain()

        val output = saved(input, SaveMode.INCREMENTAL)

        assertThat(output.startsWith(input.readBytes())).isTrue()
        assertThat(String(output, Charsets.ISO_8859_1).substring(input.length().toInt())).contains("/Prev")
        PDDocument.load(output).use { assertThat(it.getPage(0).rotation).isEqualTo(QUARTER) }
    }

    @Test
    fun `an incremental save keeps the encryption of the input`() {
        val input = encrypted()
        val revision = PDDocument.load(input, USER).use { it.encryption.revision }

        val output = saved(input, SaveMode.INCREMENTAL, password = USER)

        assertThat(output.startsWith(input.readBytes())).isTrue()
        PDDocument.load(output, USER).use { document ->
            assertThat(document.encryption.revision).isEqualTo(revision)
            assertThat(document.getPage(0).rotation).isEqualTo(QUARTER)
        }
    }

    /**
     * Ce que compte R-20 pour un ajout : l'entrée, recopiée en tête, la révision que font écrire les objets que l'outil
     * annonce ([WrittenSize.ofRevision], prouvé dans `RevisionSizeTest`), et ce qu'il dit ajouter ; ces deux derniers
     * font la révision, que lit son plafond (R-13, D-060, décision 3).
     */
    @Test
    fun `an incremental save counts its input, the revision of what the tool announces and what it adds`() {
        val input = plain()

        TestOpenings.opened(input, folder).use { document ->
            val revision = firstPageRotation(document)
            val cos = document.document.document
            val graph = ObjectGraph.of(cos, revision.touched) {}
            val rewritten = WrittenSize.ofRevision(cos, graph, ChangeTracker.predicted(graph), encrypts = false) {}
            val counted = SavePlan.measure(document, SaveMode.INCREMENTAL, input.length(), revision, checkpoint = {})

            assertThat(counted.revisionBytes).isEqualTo(rewritten + ROTATE_BYTES)
            assertThat(counted.outputBytes).isEqualTo(input.length() + counted.revisionBytes)
        }
    }

    /**
     * Une modification qui fait écrire un objet que l'outil n'a pas annoncé : la borne de la sortie ne le comptait pas.
     * C'est un défaut de l'outil, relevé avant d'écrire quoi que ce soit.
     */
    @Test
    fun `an incremental save that changes what the tool did not announce is a programming error`() {
        val input = plain()
        val output = ByteArrayOutputStream()

        TestOpenings.opened(input, folder).use { document ->
            val revision = firstPageRotation(document)
            val rotateBoth = Edit(revision) { pdf -> pdf.pages.forEach { it.rotation = QUARTER } }
            assertThrows<IllegalStateException> {
                SavePlan.save(document, Verdict.Allowed(SaveMode.INCREMENTAL, PlanTerms()), rotateBoth, output, RecordedSaveScope())
            }
        }
        assertThat(output.size()).isEqualTo(0)
    }

    /**
     * En incrémental, l'enregistrement dit ses deux empreintes, puis les octets qu'il écrit, jusqu'au dernier : la
     * progression de l'écriture va au bout de sa phase (D-060, décision 8), dans l'unité de sa borne, qui les majore.
     */
    @Test
    fun `an incremental save reports its fingerprints, then the bytes it writes up to the last`() {
        val input = plain()
        val progress = RecordedSaveScope()
        val counted = TestOpenings.opened(input, folder).use { document ->
            SavePlan.measure(document, SaveMode.INCREMENTAL, input.length(), firstPageRotation(document), checkpoint = {})
                .writeUnits
        }

        val output = saved(input, SaveMode.INCREMENTAL, progress = progress)

        assertThat(progress.steps)
            .containsExactly(RecordedSaveScope.FINGERPRINTED, RecordedSaveScope.COMPARED, RecordedSaveScope.WRITING)
            .inOrder()
        assertThat(progress.units).isInOrder()
        assertThat(progress.units.last()).isEqualTo(output.size.toLong())
        assertThat(progress.units.last()).isAtMost(counted)
    }

    /** En complet, il dit les objets qu'il écrit, jusqu'à ceux que sa borne a comptés ; il n'a pas d'empreintes. */
    @Test
    fun `a full save reports the objects it writes, up to those its bound counted`() {
        val input = plain()
        val progress = RecordedSaveScope()
        val counted = TestOpenings.opened(input, folder).use { document ->
            SavePlan.measure(document, SaveMode.FULL, input.length(), firstPageRotation(document), checkpoint = {}).writeUnits
        }

        saved(input, SaveMode.FULL, progress = progress)

        assertThat(progress.steps).containsExactly(RecordedSaveScope.WRITING)
        assertThat(progress.units).isInStrictOrder()
        assertThat(progress.units.last()).isEqualTo(counted)
    }

    /**
     * Ce que compte R-20 pour une réécriture : ce que `COSWriter` écrira du document ([WrittenSize], prouvé dans
     * `WrittenSizeTest`), puis la révision que l'outil annonce ; aucune révision tenue en mémoire.
     */
    @Test
    fun `a full save counts what the writer writes and the revision the tool announces`() {
        val input = plain()

        TestOpenings.opened(input, folder).use { document ->
            val written = WrittenSize.ofFullSave(document.document.document, encrypts = false) {}.bytes
            val counted = SavePlan.measure(document, SaveMode.FULL, input.length(), ADDING, checkpoint = {})

            assertThat(counted.outputBytes).isEqualTo(written + REVISION_BYTES)
            assertThat(counted.revisionBytes).isEqualTo(0L)
        }
    }

    /**
     * Un document chiffré se réécrit rechiffré : le compte est celui d'une écriture chiffrée, qui diffère de l'autre
     * (sans quoi ce test n'aurait pas de sujet).
     */
    @Test
    fun `a full save of an encrypted document counts an encrypted rewrite`() {
        val input = encrypted()

        TestOpenings.opened(input, folder, OWNER).use { document ->
            val encrypted = WrittenSize.ofFullSave(document.document.document, encrypts = true) {}.bytes
            val clear = WrittenSize.ofFullSave(document.document.document, encrypts = false) {}.bytes
            val counted = SavePlan.measure(document, SaveMode.FULL, input.length(), ADDING, checkpoint = {})

            assertThat(encrypted).isNotEqualTo(clear)
            assertThat(counted.outputBytes).isEqualTo(encrypted + REVISION_BYTES)
        }
    }

    /**
     * Un manque de place de la mémoire de travail, avalé pendant la modification, comme PdfBox avale parfois une erreur
     * pour réparer : l'enregistrement le relève, disque plein (D-059). Ce qu'un tampon qui n'a pas tenu a fait du
     * document ne doit pas devenir une sortie.
     */
    @Test
    fun `a lack of room swallowed during the modification is a full disk`() {
        val memory = PdfMemory(TestOpenings.scratchIn(folder), CEILING_BYTES, TestLimits.NO_WORKING_CEILING, mainMemoryBytes = 0)
        val opening = TestOpenings.opening(plain(), memory)

        (opening as Opening.Opened).document.use { document ->
            assertThrows<DiskFullException> {
                val allowed = Verdict.Allowed(SaveMode.FULL, PlanTerms())
                SavePlan.save(document, allowed, Edit(ADDING, ::swallowALackOfRoom), ByteArrayOutputStream(), RecordedSaveScope())
            }
        }
    }

    /**
     * De même, une mémoire de travail portée au-delà du plafond relatif du document, avant la place : l'enregistrement
     * relève ce refus, jamais un disque plein (D-060, décision 4).
     */
    @Test
    fun `a working memory over its ceiling, swallowed during the modification, is that refusal`() {
        val ceiling = Limit(LimitKind.WORKING_BYTES, CEILING_BYTES)
        val memory = PdfMemory(TestOpenings.scratchIn(folder), TestOpenings.UNBOUNDED, ceiling, mainMemoryBytes = 0)
        val opening = TestOpenings.opening(plain(), memory)

        (opening as Opening.Opened).document.use { document ->
            val refused = assertThrows<TooLargeException> {
                val allowed = Verdict.Allowed(SaveMode.FULL, PlanTerms())
                SavePlan.save(document, allowed, Edit(ADDING, ::swallowALackOfRoom), ByteArrayOutputStream(), RecordedSaveScope())
            }
            assertThat(refused.exceeded).isEqualTo(ceiling.exceeded)
        }
    }

    /** Un flux bien plus grand que [CEILING_BYTES], dont l'échec est avalé. */
    private fun swallowALackOfRoom(document: PDDocument) {
        try {
            document.document.createCOSStream().createRawOutputStream().use { it.write(ByteArray(BEYOND_CEILING_BYTES)) }
        } catch (expected: IOException) {
            // Avalé, comme PdfBox le ferait : c'est ce que l'enregistrement doit relever.
        }
    }

    /**
     * Ouvre [input] par la vraie ouverture, l'enregistre selon [mode] et [terms], et rend la sortie ; [progress] note ce
     * que l'enregistrement dit de son avancée.
     */
    private fun saved(
        input: File,
        mode: SaveMode,
        terms: PlanTerms = PlanTerms(),
        password: String? = null,
        progress: RecordedSaveScope = RecordedSaveScope(),
    ): ByteArray = TestOpenings.opened(input, folder, password).use { document ->
        ByteArrayOutputStream().also { output ->
            val revision = firstPageRotation(document)
            val edit = Edit(revision, ::rotateFirstPage)
            SavePlan.save(document, Verdict.Allowed(mode, terms), edit, output, progress)
        }.toByteArray()
    }

    /** Ce qu'annonce [rotateFirstPage] : la première page, et ce que `/Rotate` y ajoute. */
    private fun firstPageRotation(document: OpenedDocument) =
        Revision(listOf(document.document.getPage(0).cosObject), ROTATE_BYTES)

    private fun rotateFirstPage(document: PDDocument) {
        document.getPage(0).rotation = QUARTER
    }

    /** Deux pages, sans chiffrement ; [catalog] peut retoucher le catalogue avant l'écriture. */
    private fun plain(catalog: (COSDictionary) -> Unit = {}): File = File(folder, "entree.pdf").also { file ->
        PDDocument().use { document ->
            repeat(PAGES) { document.addPage(PDPage()) }
            catalog(document.documentCatalog.cosObject)
            document.save(file)
        }
    }

    /**
     * Deux pages, en RC4 de 128 bits (révision 3) : mot de passe propriétaire et utilisateur, qui permet d'imprimer et
     * d'assembler, pas de modifier ni d'extraire. Son dictionnaire de chiffrement porte aussi [LEFTOVER], une entrée
     * que la norme ne connaît pas, et que PdfBox n'écrase pas en le remplissant.
     */
    private fun encrypted(): File = File(folder, "chiffre.pdf").also { file ->
        PDDocument().use { document ->
            repeat(PAGES) { document.addPage(PDPage()) }
            val rights = AccessPermission().apply {
                setCanModify(false)
                setCanExtractContent(false)
                setCanAssembleDocument(true)
                setCanPrint(true)
            }
            document.protect(
                StandardProtectionPolicy(OWNER, USER, rights).apply {
                    encryptionKeyLength = RC4_128_BITS
                    isPreferAES = false
                },
            )
            document.encryption.cosObject.setBoolean(LEFTOVER, true)
            document.save(file)
        }
    }

    private fun permissionsOf(output: ByteArray): COSDictionary? =
        PDDocument.load(output).use { it.documentCatalog.cosObject.getCOSDictionary(COSName.PERMS) }

    private fun ByteArray.startsWith(prefix: ByteArray) = size >= prefix.size && copyOf(prefix.size).contentEquals(prefix)

    private companion object {
        const val PAGES = 2
        const val QUARTER = 90
        const val OWNER = "proprio"
        const val USER = "lecteur"
        const val RC4_128_BITS = 128
        const val AES_256_REVISION = 6

        /** Ce que l'outil annonce ajouter au document ([Revision.addedBytes]). */
        const val REVISION_BYTES = 4_096L

        /** Une modification qui n'annonce aucun objet changé, et ajoute [REVISION_BYTES]. */
        val ADDING = Revision(emptyList(), REVISION_BYTES)

        /** Ce que `/Rotate 90` ajoute à une page, et sa marge. */
        const val ROTATE_BYTES = 32L

        /** Seize pages de PdfBox : un document de deux pages vides n'en demande aucune. */
        const val CEILING_BYTES = 64L * 1024
        const val BEYOND_CEILING_BYTES = 1024 * 1024
        val LEFTOVER: COSName = COSName.getPDFName("Reste")
        val UR3: COSName = COSName.getPDFName("UR3")
        val UR: COSName = COSName.getPDFName("UR")
        val OTHER: COSName = COSName.getPDFName("Autre")
    }
}
