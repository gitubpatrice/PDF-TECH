package com.pdftech.pdf_tech.engine.write

import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf.Table
import com.pdftech.pdf_tech.engine.document.PageTree
import com.pdftech.pdf_tech.engine.document.SaveMode
import com.pdftech.pdf_tech.engine.document.TestOpenings
import com.pdftech.pdf_tech.engine.document.Verdict
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random

/**
 * [WrittenSize.ofRevision] borne la révision qu'ajoute [IncrementalWriter], sans l'écrire (R-20, D-060, décision 7) :
 * chaque cas mesure la révision au plan, puis l'écrit par [SavePlan], et vérifie que l'écrit ne dépasse pas la borne, ni
 * la borne trois fois l'écrit plus 8 Kio ([assertBounds]). Les cas sont ceux où `COSWriter` écrit autre chose que les
 * dictionnaires qu'on lui passe : deux tables, des chaînes et des flux chiffrés, des dictionnaires de tableau et des
 * nombres devenus objets neufs, un tableau marqué, un parent qui porte ses pages en ligne, un `/ID` désigné par une
 * référence. Un flux plus long que son `/Length` se mesure sous Android (`LongerThanDeclaredTest`).
 */
class RevisionSizeTest {

    @TempDir
    lateinit var folder: File

    @Test
    fun `a revision of a file with a classic table`() {
        assertBounds(XrefFiles.pages(File(folder, "classique.pdf"), PAGES, streamTable = false))
    }

    @Test
    fun `a revision of a file with a stream table`() {
        assertBounds(XrefFiles.pages(File(folder, "en-flux.pdf"), PAGES, streamTable = true))
    }

    /**
     * Un fichier hybride reçoit deux tables, chacune avec son trailer, et le premier élément de `/ID`, de seize Kio,
     * s'y écrit deux fois : dans le dictionnaire de la table en flux, et dans le trailer classique. La borne, qui mesure
     * le `/ID` que la révision écrit ([IncrementalWriter.revisionId]), ne peut compter une table de moins sans que cela
     * se voie.
     */
    @Test
    fun `a revision of a hybrid file writes both tables, and its long identifier twice`() {
        val input = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
            .put(2, "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>")
            .putStream(5, mapOf(3 to PAGE_BODY, 4 to PAGE_BODY))
            .write(File(folder, "hybride.pdf"), Table.HYBRID, trailer = "/ID [<${longIdHex()}> <00>]")

        val written = assertBounds(input) { document ->
            assertThat(document.document.trailer.getLong(COSName.XREF_STM)).isNotEqualTo(-1L)
        }

        assertThat(written).isGreaterThan(2L * LONG_ID_BYTES * 2)
    }

    /**
     * Un `/ID` désigné par une référence : la révision l'écrit en ligne, son premier élément gardé
     * ([IncrementalWriter.revisionId]), ici de seize Kio, qu'une référence de quelques octets ne compterait pas.
     */
    @Test
    fun `an identifier designated by a reference is counted as the revision writes it`() {
        val input = IrregularFiles.onePage(File(folder, "id-designe.pdf"), "/ID 9 0 R", mapOf(9 to "[<${longIdHex()}> <00>]"))

        assertThat(assertBounds(input)).isGreaterThan(2L * LONG_ID_BYTES)
    }

    /** Chiffrée, chaque chaîne d'une page récrite s'écrit chiffrée, en hexadécimal : plus du double de ses octets. */
    @Test
    fun `a revision of an RC4 file writes its strings encrypted`() {
        assertBounds(encryptedPages(File(folder, "rc4.pdf"), aes = false), USER)
    }

    @Test
    fun `a revision of an AES file writes its strings encrypted`() {
        assertBounds(encryptedPages(File(folder, "aes.pdf"), aes = true), USER)
    }

    /**
     * Un flux neuf dans une révision chiffrée : PdfBox lui ajoute le vecteur et le bourrage d'AES (17 à 32 octets), et la
     * borne les compte. Seul ce flux sépare les deux mesures : le terme se voit, là où les marges d'un objet le
     * cacheraient.
     */
    @Test
    fun `a new stream in an encrypted revision counts what AES adds to it`() {
        val input = encryptedPages(File(folder, "aes-flux.pdf"), aes = true)

        TestOpenings.opened(input, folder, USER).use { opened ->
            val document = opened.document.document
            val page = opened.document.getPage(0).cosObject
            val before = cipherBytes(document, page)
            val stream = document.createCOSStream().apply {
                setItem(MARK, MARK)
                createRawOutputStream().use { it.write(Random(SEED).nextBytes(STREAM_BYTES)) }
            }
            page.setItem(NEW_STREAM, stream)
            val counted = revisionBytes(document, page, encrypts = true)
            val cipher = cipherBytes(document, page) - before
            val output = ByteArrayOutputStream()
            val graph = ObjectGraph.of(document, listOf(page)) {}
            IncrementalWriter.write(opened.document, opened.source, ChangeTracker.predicted(graph).dictionaries, output) {}
            val revision = output.toByteArray().copyOfRange(input.length().toInt(), output.size())
            val marked = checkNotNull(MARKED_STREAM.find(revision.toString(Charsets.ISO_8859_1))) { "flux marqué absent" }
            val added = checkNotNull(LENGTH.find(marked.value)).groupValues[1].toLong() - STREAM_BYTES

            assertThat(added).isIn(Range.closed(AES_LEAST_BYTES, AES_MOST_BYTES))
            assertThat(cipher).isAtLeast(added)
            assertThat(revision.size.toLong()).isAtMost(counted)
        }
    }

    /**
     * Ce que la révision garde ne se compte pas : le contenu des pages tournées, qu'elles désignent, et le catalogue, qui
     * ne s'écrit pas. Une borne qui compterait tout le document dépasserait de loin trois fois l'écrit.
     */
    @Test
    fun `what a revision keeps is not counted`() {
        val input = File(folder, "contenus.pdf").also { file ->
            PDDocument().use { document ->
                repeat(PAGES) { page ->
                    val content = document.document.createCOSStream()
                    content.createRawOutputStream().use { it.write(Random(SEED + page).nextBytes(CONTENT_BYTES)) }
                    document.addPage(PDPage().apply { cosObject.setItem(COSName.CONTENTS, content) })
                }
                document.documentCatalog.cosObject.setItem(DATA, integers(CATALOG_VALUES))
                document.save(file)
            }
        }

        assertBounds(input)
    }

    /** Une page écrite en ligne dans les `/Kids` de son parent : le parent s'écrit, et chaque page en objet neuf. */
    @Test
    fun `pages written in line in their parent make it written, with each page as a new object`() {
        val kids = List(PAGES) { "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>" }.joinToString(" ", "[", "]")
        val input = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
            .put(2, "<< /Type /Pages /Kids $kids /Count $PAGES >>")
            .write(File(folder, "pages-en-ligne.pdf"))

        assertBounds(input)
    }

    /** Les annotations d'un tableau `/Annots` en ligne : des dictionnaires de tableau, récrits en objets neufs. */
    @Test
    fun `the dictionaries of an annotation array in line become new objects`() {
        val input = File(folder, "annotations-en-ligne.pdf").also { file ->
            PDDocument().use { document ->
                repeat(PAGES) {
                    val annotations = COSArray()
                    repeat(ANNOTATIONS) { index -> annotations.add(annotation(index).apply { isDirect = true }) }
                    document.addPage(PDPage().apply { cosObject.setItem(COSName.ANNOTS, annotations) })
                }
                document.save(file)
            }
        }

        assertBounds(input)
    }

    /** Un tableau numéroté changé : marqué, il s'écrit avec la page qui le désigne, et ses dictionnaires en objets neufs. */
    @Test
    fun `a numbered array that changes is written with the page that designates it`() {
        val annotations = List(ANNOTATIONS) { "<< /Subtype /Text /Rect [0 0 10 10] /Contents (note $it) >>" }
        val input = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
            .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
            .put(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Annots 4 0 R >>")
            .put(4, annotations.joinToString(" ", "[", "]"))
            .write(File(folder, "tableau-numerote.pdf"))
        val addAnnotation = Change(
            announce = { document -> Revision(listOf(annotsOf(document)), NEW_OBJECT_BYTES) },
            apply = { document -> annotsOf(document).add(annotation(ANNOTATIONS)) },
        )

        assertBounds(input, change = addAnnotation)
    }

    /**
     * Une référence vers un nombre : le nombre n'a pas de clé, et s'écrit en objet neuf avec la page qui le désigne. Une
     * table classique, dont les entrées ne se compriment pas : chaque nombre écrit y pèse plus que la marge d'une
     * référence, et une borne qui ne les compterait pas se voit.
     */
    @Test
    fun `references to numbers are written as new objects`() {
        val first = FIRST_NUMBER
        val references = List(NUMBERS) { "${first + it} 0 R" }.joinToString(" ", "[", "]")
        val pdf = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
            .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
            .put(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Valeurs $references >>")
        repeat(NUMBERS) { pdf.put(first + it, "${LARGE_VALUE + it}") }

        assertBounds(pdf.write(File(folder, "nombres.pdf"), Table.CLASSIC))
    }

    /**
     * Une page aux ressources en ligne de plusieurs Mo : la page récrite les porte toutes, et la borne les compte. En
     * ligne parce que directes : sinon `COSWriter` les écrit à part, en objet, que la révision garde.
     */
    @Test
    fun `a page whose resources weigh megabytes in line counts them`() {
        val input = File(folder, "grosses-ressources.pdf").also { file ->
            PDDocument().use { document ->
                val resources = COSDictionary().apply {
                    setItem(DATA, integers(LARGE_ARRAY))
                    isDirect = true
                }
                document.addPage(PDPage().apply { cosObject.setItem(COSName.RESOURCES, resources) })
                document.save(file)
            }
        }
        assertThat(input.length()).isGreaterThan(MEGABYTES)

        assertThat(assertBounds(input)).isGreaterThan(MEGABYTES)
    }

    /**
     * La révision de [change] sur [input], ouvert avec [password] et vu par [opened] : mesurée au plan, puis écrite par
     * [SavePlan], qui vérifie aussi que la prévision contient les changements. L'écrit tient dans la borne, et la borne ne
     * dépasse pas [LOOSENESS] fois l'écrit, plus [SLACK_BYTES]. Rend les octets de la révision écrite.
     */
    private fun assertBounds(
        input: File,
        password: String? = null,
        change: Change = rotation,
        opened: (PDDocument) -> Unit = {},
    ): Long = TestOpenings.opened(input, folder, password).use { document ->
        opened(document.document)
        val revision = change.announce(document.document)
        val counted = SavePlan.measure(document, SaveMode.INCREMENTAL, input.length(), revision) {}.revisionBytes
        val output = ByteArrayOutputStream()
        val edit = Edit(revision, change.apply)
        SavePlan.save(document, Verdict.Allowed(SaveMode.INCREMENTAL, PlanTerms()), edit, output, RecordedSaveScope())
        val written = output.size() - input.length()

        assertThat(written).isAtMost(counted)
        assertThat(counted).isAtMost(written * LOOSENESS + SLACK_BYTES)
        written
    }

    /** La révision que fait écrire [page], dans [document] tel qu'il est. */
    private fun revisionBytes(document: COSDocument, page: COSDictionary, encrypts: Boolean): Long {
        val graph = ObjectGraph.of(document, listOf(page)) {}
        return WrittenSize.ofRevision(document, graph, ChangeTracker.predicted(graph), encrypts) {}
    }

    /** Ce que la borne compte de plus quand la révision de [page] est chiffrée. */
    private fun cipherBytes(document: COSDocument, page: COSDictionary): Long =
        revisionBytes(document, page, encrypts = true) - revisionBytes(document, page, encrypts = false)

    /**
     * [PAGES] pages, chacune avec une chaîne de [NOTE_BYTES] octets ; chiffré en 128 bits, AES ou RC4, mots de passe
     * propriétaire et utilisateur.
     */
    private fun encryptedPages(file: File, aes: Boolean): File = file.also {
        PDDocument().use { document ->
            repeat(PAGES) { document.addPage(PDPage().apply { cosObject.setString(NOTE, "n".repeat(NOTE_BYTES)) }) }
            val policy = StandardProtectionPolicy(OWNER, USER, AccessPermission()).apply {
                encryptionKeyLength = KEY_BITS
                isPreferAES = aes
            }
            document.protect(policy)
            document.save(file)
        }
    }

    /** Une modification : ce qu'elle annonce, et ce qu'elle fait. */
    private class Change(val announce: (PDDocument) -> Revision, val apply: (PDDocument) -> Unit)

    private companion object {
        const val PAGES = 40
        const val ANNOTATIONS = 300
        const val NUMBERS = 2_000
        const val FIRST_NUMBER = 10
        const val LARGE_VALUE = 100_000L
        const val LARGE_ARRAY = 400_000
        const val CATALOG_VALUES = 20_000
        const val CONTENT_BYTES = 4_096
        const val MEGABYTES = 2L * 1024 * 1024
        const val LONG_ID_BYTES = 16 * 1024
        const val NOTE_BYTES = 2_048
        const val STREAM_BYTES = 64 * 1024
        const val SEED = 20_261_210
        const val KEY_BITS = 128
        const val QUARTER = 90

        /** Ce que `/Rotate 90` ajoute à une page, et sa marge (D-060, décision 7). */
        const val ROTATE_BYTES = 32L

        /** Une annotation neuve, son en-tête et ses entrées de table. */
        const val NEW_OBJECT_BYTES = 512L

        /** Ce qu'AES ajoute à un flux : son vecteur de seize octets, et un bourrage d'un à seize. */
        const val AES_LEAST_BYTES = 17L
        const val AES_MOST_BYTES = 32L
        const val LOOSENESS = 3
        const val SLACK_BYTES = 8L * 1024
        const val OWNER = "proprio"
        const val USER = "lecteur"
        const val PAGE_BODY = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>"
        val NOTE: COSName = COSName.getPDFName("Note")
        val DATA: COSName = COSName.getPDFName("Donnees")
        val MARK: COSName = COSName.getPDFName("Marque")
        val NEW_STREAM: COSName = COSName.getPDFName("FluxNeuf")

        /**
         * Le dictionnaire du flux marqué de [MARK], où `/Length` précède la marque (`COSStream` la pose à sa
         * création) : des noms et des nombres, sans chevron.
         */
        val MARKED_STREAM = Regex("""<<[^<>]*/Marque /Marque[^<>]*>>""")
        val LENGTH = Regex("""/Length (\d+)""")

        /** Pivoter : chaque page distincte d'un quart de tour, annoncée avant. */
        val rotation = Change(
            announce = { document -> pagesOf(document).let { Revision(it, ROTATE_BYTES * it.size) } },
            apply = { document -> pagesOf(document).forEach { it.setInt(COSName.ROTATE, QUARTER) } },
        )

        /** [LONG_ID_BYTES] octets d'un identifiant, en hexadécimal. */
        fun longIdHex() = Random(SEED).nextBytes(LONG_ID_BYTES).joinToString("") { "%02x".format(it) }

        fun pagesOf(document: PDDocument): List<COSDictionary> = PageTree.of(document.documentCatalog.cosObject) {}.pages

        fun annotsOf(document: PDDocument): COSArray = document.getPage(0).cosObject.getDictionaryObject(COSName.ANNOTS) as COSArray

        /** [count] entiers de six chiffres, en ligne. */
        fun integers(count: Int) = COSArray().apply { repeat(count) { add(COSInteger.get(LARGE_VALUE + it.toLong())) } }

        fun annotation(index: Int): COSBase = COSDictionary().apply {
            setItem(COSName.SUBTYPE, COSName.getPDFName("Text"))
            setString(COSName.CONTENTS, "note $index")
        }
    }
}
