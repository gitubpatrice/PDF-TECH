package com.pdftech.pdf_tech.engine.write

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.SaveMode
import com.pdftech.pdf_tech.engine.document.TestOpenings
import com.pdftech.pdf_tech.engine.document.Verdict
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random

/**
 * [WrittenSize] borne ce que `COSWriter` écrit d'un document, sans l'écrire (R-20, D-059) : chaque cas compare la borne
 * à la réécriture complète que fait [SavePlan], par le même `COSWriter`, et vérifie qu'elle n'est ni dépassée, ni
 * démesurée ([assertBounds]). Les structures sont celles où PdfBox écrit autre chose que ce que l'entrée contient : un
 * flux d'objets remis en clair, des dictionnaires de tableau devenus objets, un objet écrit à chaque endroit qui le
 * désigne, un document rechiffré.
 */
class WrittenSizeTest {

    @TempDir
    lateinit var folder: File

    /** De gros objets très compressibles, dans un flux d'objets : la réécriture complète les écrit en clair. */
    @Test
    fun `objects packed in an object stream are written out in the clear`() {
        val members = List(LARGE_MEMBERS) { numbers() }

        assertBounds(ObjectStreamFiles.write(File(folder, "gros-objets.pdf"), members))
    }

    /** Des milliers de petits objets : ce qui pèse, c'est ce que la réécriture ajoute à chacun. */
    @Test
    fun `what the rewrite adds to each small object is counted`() {
        val members = List(TINY_MEMBERS) { "<< /N $it >>" }

        assertBounds(ObjectStreamFiles.write(File(folder, "petits-objets.pdf"), members))
    }

    /**
     * Des milliers de petits dictionnaires écrits dans un tableau, comme les `/K` d'un PDF balisé : PdfBox 2.0 réécrit
     * chacun en objet à part, puisque son parseur ne marque directes que les valeurs d'un dictionnaire.
     */
    @Test
    fun `the dictionaries of an array are rewritten as objects`() {
        val array = List(TINY_MEMBERS) { "<< /N $it >>" }.joinToString(" ", "[", "]")

        assertBounds(ObjectStreamFiles.write(File(folder, "tableau.pdf"), listOf(array)))
    }

    /** Sans chiffrement, PdfBox 2.0 écrit un objet qui n'est pas un dictionnaire à chaque endroit qui le désigne. */
    @Test
    fun `an array is written again wherever it is referenced`() {
        val referrers = List(LARGE_MEMBERS) { "<< /Partage ${ObjectStreamFiles.FIRST_MEMBER} 0 R >>" }

        assertBounds(ObjectStreamFiles.write(File(folder, "partage.pdf"), listOf(numbers()) + referrers))
    }

    /** Au bout d'une chaîne de références, PdfBox écrit le dictionnaire même, en ligne, à chaque endroit. */
    @Test
    fun `a dictionary reached through a chain of references is written wherever the chain starts`() {
        val first = ObjectStreamFiles.FIRST_MEMBER
        val chain = listOf("${first + 1} 0 R", "<< /Gros ${numbers()} >>")
        val referrers = List(LARGE_MEMBERS) { "<< /Chaine $first 0 R >>" }

        assertBounds(ObjectStreamFiles.write(File(folder, "chaine.pdf"), chain + referrers))
    }

    /**
     * Rechiffré : PdfBox garde chaque référence (le tableau partagé s'écrit une fois), et chaque chaîne s'écrit
     * chiffrée, en hexadécimal, plus du double de ses octets ; chaque flux prend le vecteur et le bourrage d'AES.
     */
    @Test
    fun `an encrypted rewrite keeps its references and counts its strings and streams encrypted`() {
        assertBounds(encryptedWithStrings(), OWNER)
    }

    /** Chaque niveau désigne dix fois le suivant : 10²⁰ copies, plus que tout disque, comptées en un instant. */
    @Test
    @Timeout(value = LINEAR_SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `sharing that cascades is counted once per object and saturates`() {
        val first = ObjectStreamFiles.FIRST_MEMBER
        val levels = List(CASCADE_DEPTH - 1) { level ->
            List(FAN_OUT) { "${first + level + 1} 0 R" }.joinToString(" ", "[", "]")
        }
        val input = ObjectStreamFiles.write(File(folder, "cascade.pdf"), levels + "[1]")

        val counted = TestOpenings.opened(input, folder).use { fullSaveBytes(it) }

        assertThat(counted).isEqualTo(Long.MAX_VALUE)
    }

    /**
     * Deux tableaux qui se désignent l'un l'autre : `COSWriter`, qui les écrit en ligne, descend sans fin jusqu'au
     * débordement de sa pile (`Internal`) ; la borne, elle, finit.
     */
    @Test
    fun `a loop of objects written in line ends the count but not the rewrite`() {
        val first = ObjectStreamFiles.FIRST_MEMBER
        val input = ObjectStreamFiles.write(File(folder, "boucle.pdf"), listOf("[${first + 1} 0 R]", "[$first 0 R]"))

        TestOpenings.opened(input, folder).use { document ->
            assertThat(fullSaveBytes(document)).isLessThan(SMALL_DOCUMENT_BYTES)
            assertThrows<StackOverflowError> { rewrite(document) }
        }
    }

    /**
     * Un dictionnaire désigné par des centaines d'objets s'écrit une fois : il se mesure une fois. Le compte reste
     * linéaire, en points d'annulation, une borne que l'arbre des pages, qui boucle par `/Parent`, ferait sauter.
     */
    @Test
    fun `each object is measured once, however many refer to it`() {
        val first = ObjectStreamFiles.FIRST_MEMBER
        val referrers = List(LARGE_MEMBERS) { "<< /Partage $first 0 R >>" }
        val input = ObjectStreamFiles.write(File(folder, "dictionnaire-partage.pdf"), listOf("<< /Gros ${numbers()} >>") + referrers)
        var checkpoints = 0

        TestOpenings.opened(input, folder).use { document ->
            WrittenSize.ofFullSave(document.document.document, encrypts = false) {
                if (++checkpoints > LINEAR_CHECKPOINTS) throw JobCancelledException()
            }
        }
    }

    /** Deux références qui se désignent l'une l'autre : la chaîne se suit une fois, et compte pour un objet nul. */
    @Test
    @Timeout(value = LINEAR_SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `a chain of references that loops is followed once`() {
        val first = ObjectStreamFiles.FIRST_MEMBER
        val input = ObjectStreamFiles.write(File(folder, "chaine-boucle.pdf"), listOf("${first + 1} 0 R", "$first 0 R"))

        val counted = TestOpenings.opened(input, folder).use { fullSaveBytes(it) }

        assertThat(counted).isLessThan(SMALL_DOCUMENT_BYTES)
    }

    /**
     * L'annulation se lit à chaque valeur, donc dans un seul gros objet : ici un tableau de [TINY_MEMBERS] entiers, dans
     * un document de quelques objets.
     */
    @Test
    fun `the count reads the cancellation within a single large object`() {
        val array = (1..TINY_MEMBERS).joinToString(" ", "[", "]")
        val input = ObjectStreamFiles.write(File(folder, "un-gros-objet.pdf"), listOf(array))
        var checkpoints = 0

        TestOpenings.opened(input, folder).use { document ->
            assertThrows<JobCancelledException> {
                WrittenSize.ofFullSave(document.document.document, encrypts = false) {
                    if (++checkpoints > FEW_OBJECTS) throw JobCancelledException()
                }
            }
        }
    }

    /**
     * La réécriture complète de [input], ouvert avec [password], tient dans la borne, et la borne ne dépasse pas
     * [LOOSENESS] fois ce qu'elle écrit, plus [SLACK_BYTES] : une borne démesurée refuserait des documents qui tiennent.
     */
    private fun assertBounds(input: File, password: String? = null) =
        TestOpenings.opened(input, folder, password).use { document ->
            val counted = fullSaveBytes(document)
            val written = rewrite(document).toLong()

            assertThat(written).isAtMost(counted)
            assertThat(counted).isAtMost(written * LOOSENESS + SLACK_BYTES)
        }

    private fun fullSaveBytes(document: OpenedDocument): Long =
        WrittenSize.ofFullSave(document.document.document, encrypts = document.facts.encryption != null) {}

    /** La réécriture complète de [document] par [SavePlan], rechiffrée s'il était chiffré : ses octets. */
    private fun rewrite(document: OpenedDocument): Int = ByteArrayOutputStream().also { output ->
        SavePlan.save(document, Verdict.Allowed(SaveMode.FULL, PlanTerms()), modify = {}, output, checkpoint = {})
    }.size()

    /** Un tableau de [LARGE_ARRAY] entiers. */
    private fun numbers() = (1..LARGE_ARRAY).joinToString(" ", "[", "]")

    /**
     * Une page, des centaines de chaînes ASCII, chacune dans un dictionnaire qui désigne aussi un tableau partagé de
     * [SHARED_ARRAY] entiers, et un flux de données aléatoires ; en AES-128, propriétaire et utilisateur.
     */
    private fun encryptedWithStrings(): File = File(folder, "chiffre-chaines.pdf").also { file ->
        PDDocument().use { document ->
            document.addPage(PDPage())
            val shared = COSObject(COSArray().apply { (1..SHARED_ARRAY).forEach { add(COSInteger.get(it.toLong())) } })
            val members = COSArray()
            repeat(STRING_MEMBERS) { index ->
                members.add(
                    COSDictionary().apply {
                        setString(TEXT, "texte $index ".repeat(STRING_REPEAT))
                        setItem(SHARED, shared)
                    },
                )
            }
            val stream = document.document.createCOSStream()
            stream.createRawOutputStream().use { it.write(Random(SEED).nextBytes(STREAM_BYTES)) }
            document.documentCatalog.cosObject.setItem(MEMBERS, members)
            document.documentCatalog.cosObject.setItem(DATA, stream)
            document.protect(
                StandardProtectionPolicy(OWNER, USER, AccessPermission()).apply { encryptionKeyLength = AES_128_BITS },
            )
            document.save(file)
        }
    }

    private companion object {
        const val LARGE_MEMBERS = 200
        const val LARGE_ARRAY = 300
        const val SHARED_ARRAY = 2_000
        const val TINY_MEMBERS = 2_000
        const val STRING_MEMBERS = 500
        const val STRING_REPEAT = 20
        const val STREAM_BYTES = 64 * 1024
        const val SEED = 20_261_210
        const val CASCADE_DEPTH = 20
        const val FAN_OUT = 10
        const val LINEAR_SECONDS = 10L
        const val SMALL_DOCUMENT_BYTES = 64L * 1024

        /** Plus que les objets d'un document fait d'un seul membre : la page, son arbre, le catalogue, le membre. */
        const val FEW_OBJECTS = 100

        /**
         * Les valeurs du document partagé, quelques fois : son tableau, les références des membres et des référents. Le
         * mesurer à chaque référent en ferait plus de soixante mille.
         */
        const val LINEAR_CHECKPOINTS = 5_000
        const val LOOSENESS = 3
        const val SLACK_BYTES = 8L * 1024
        const val AES_128_BITS = 128
        const val OWNER = "proprio"
        const val USER = "lecteur"
        val TEXT: COSName = COSName.getPDFName("Texte")
        val SHARED: COSName = COSName.getPDFName("Partage")
        val MEMBERS: COSName = COSName.getPDFName("Membres")
        val DATA: COSName = COSName.getPDFName("Donnees")
    }
}
