package com.pdftech.pdf_tech.engine.write

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.Opening
import com.pdftech.pdf_tech.engine.document.PdfMemory
import com.pdftech.pdf_tech.engine.document.SaveMode
import com.pdftech.pdf_tech.engine.document.Verdict
import com.pdftech.pdf_tech.engine.document.openedWithOwnerPassword
import com.pdftech.pdf_tech.engine.job.JobCancelledException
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
import java.io.RandomAccessFile

/**
 * [SavePlan] exécute le mode que la garde a choisi (D-049, D-057) : une réécriture complète, droits d'usage retirés si
 * les termes les disent perdus, rechiffrée en AES-256 avec les deux mots de passe et les droits de l'utilisateur ; un
 * ajout qui commence par les octets mêmes de l'entrée, son chiffrement gardé. Les documents sont ouverts par la vraie
 * ouverture du moteur ; la modification tourne la première page d'un quart de tour.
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

    /** Ce que compte R-20 pour un ajout : l'entrée, recopiée en tête, et la révision que l'outil annonce. */
    @Test
    fun `an incremental save counts its input and the revision the tool announces`() {
        val input = ObjectStreamFiles.write(File(folder, "gros-objets.pdf"), largeMembers())

        val counted = opened(input, null).use { document ->
            SavePlan.outputBytes(document, SaveMode.INCREMENTAL, input.length(), REVISION_BYTES, checkpoint = {})
        }

        assertThat(counted).isEqualTo(input.length() + REVISION_BYTES)
    }

    /** De gros objets très compressibles, dans un flux d'objets : la réécriture complète les écrit en clair. */
    @Test
    fun `a full save counts the object streams it writes out in the clear`() {
        assertAFullSaveFitsItsCount(ObjectStreamFiles.write(File(folder, "gros-objets.pdf"), largeMembers()))
    }

    /**
     * Des milliers de petits dictionnaires : ce qui pèse, c'est ce que la réécriture ajoute à chacun (un objet qui
     * n'est pas un dictionnaire, PdfBox 2.0 l'écrit en ligne, là où il est désigné, et ne lui ajoute rien).
     */
    @Test
    fun `a full save counts what it adds to each object`() {
        val members = List(TINY_MEMBERS) { "<< /N $it >>" }

        assertAFullSaveFitsItsCount(ObjectStreamFiles.write(File(folder, "petits-objets.pdf"), members))
    }

    /** Un flux d'objets qui ne se décode pas n'arrête pas le compte : PdfBox, tolérant, en a ouvert le document. */
    @Test
    fun `an object stream that does not decode does not stop the count`() {
        val input = ObjectStreamFiles.write(File(folder, "illisible.pdf"), largeMembers(), decodes = false)

        val counted = opened(input, null).use { document ->
            SavePlan.outputBytes(document, SaveMode.FULL, input.length(), REVISION_BYTES, checkpoint = {})
        }

        assertThat(counted).isAtLeast(input.length() + REVISION_BYTES)
    }

    /** Les flux d'objets se décodent en entier pour être comptés : l'annulation se lit pendant ce temps. */
    @Test
    fun `counting the object streams reads the cancellation`() {
        val input = ObjectStreamFiles.write(File(folder, "gros-objets.pdf"), largeMembers())

        opened(input, null).use { document ->
            assertThrows<JobCancelledException> {
                SavePlan.outputBytes(document, SaveMode.FULL, input.length(), REVISION_BYTES) {
                    throw JobCancelledException()
                }
            }
        }
    }

    /**
     * La réécriture complète de [input] tient dans ce que [SavePlan.outputBytes] en compte, l'estimation faite avant la
     * modification, comme la tâche la fait ; et elle dépasse l'entrée et la révision, sans quoi le test n'aurait pas de
     * sujet.
     */
    private fun assertAFullSaveFitsItsCount(input: File) = opened(input, null).use { document ->
        val counted = SavePlan.outputBytes(document, SaveMode.FULL, input.length(), REVISION_BYTES, checkpoint = {})
        val output = ByteArrayOutputStream().also { out ->
            SavePlan.save(document, Verdict.Allowed(SaveMode.FULL, PlanTerms()), ::rotateFirstPage, out, checkpoint = {})
        }

        assertThat(output.size().toLong()).isGreaterThan(input.length() + REVISION_BYTES)
        assertThat(output.size().toLong()).isAtMost(counted)
    }

    private fun largeMembers() = List(LARGE_MEMBERS) { (1..LARGE_ARRAY).joinToString(" ", "[", "]") }

    /** Ouvre [input] par la vraie ouverture, l'enregistre selon [mode] et [terms], et rend la sortie. */
    private fun saved(
        input: File,
        mode: SaveMode,
        terms: PlanTerms = PlanTerms(),
        password: String? = null,
    ): ByteArray = opened(input, password).use { document ->
        ByteArrayOutputStream().also { output ->
            SavePlan.save(document, Verdict.Allowed(mode, terms), ::rotateFirstPage, output, checkpoint = {})
        }.toByteArray()
    }

    private fun opened(input: File, password: String?): OpenedDocument {
        val channel = RandomAccessFile(input, "r").channel
        val memory = PdfMemory(File(folder, "scratch").apply { mkdirs() })
        val opening = DocumentOpener.open(channel, password?.let(::Password), memory, checkpoint = {})
        return (opening as Opening.Opened).document
    }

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

        /** Ce que l'outil annonce écrire dans sa révision (`DocumentTool.revisionBytes`). */
        const val REVISION_BYTES = 4_096L
        const val LARGE_MEMBERS = 200
        const val LARGE_ARRAY = 300
        const val TINY_MEMBERS = 2_000
        val LEFTOVER: COSName = COSName.getPDFName("Reste")
        val UR3: COSName = COSName.getPDFName("UR3")
        val UR: COSName = COSName.getPDFName("UR")
        val OTHER: COSName = COSName.getPDFName("Autre")
    }
}
