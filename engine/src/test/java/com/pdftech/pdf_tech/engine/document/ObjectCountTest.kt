package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.Deflater

/**
 * Ce que compte la passe d'avant PdfBox (R-13, D-060, décision 3), sur des PDF écrits à la main : les entrées en usage
 * de chaque section, comme `COSParser` et `PDFXrefStreamParser` les lisent, le `/N` de chaque flux d'objets désigné, le
 * `/Size` de la dernière section, et le chiffrement nommé dans la chaîne.
 */
class ObjectCountTest {
    @TempDir
    lateinit var folder: File

    /** Les entrées `n` d'une table, sauf à la position 0, que `COSParser` ignore ; les `f` ne comptent pas. */
    @Test
    fun `counts the entries in use of a classic table as COSParser reads them`() {
        val pdf = Pdf().obj(1, CATALOG).obj(2, "<< >>")
        val lines = "0 4\n$FREE${used(pdf.offsetOf(1))}${used(pdf.offsetOf(2))}${used(0)}9 1\n${used(pdf.offsetOf(2))}"

        assertThat(count(pdf.bytes(pdf.table(lines, "/Size 1 /Root 1 0 R"))).objects).isEqualTo(3L)
        assertThat(count(pdf.bytes(pdf.table(lines, "/Size 1000 /Root 1 0 R"))).objects).isEqualTo(1000L)
    }

    /** Un ajout incrémental : ses entrées s'ajoutent à celles de la section d'avant, l'objet redéfini compris. */
    @Test
    fun `adds the entries of every section of the chain`() {
        val pdf = Pdf().obj(1, CATALOG).obj(2, "<< >>")
        val first = pdf.table("0 3\n$FREE${used(pdf.offsetOf(1))}${used(pdf.offsetOf(2))}", "/Size 3 /Root 1 0 R")
        pdf.obj(2, "<< /Revu 1 >>").obj(3, "<< >>")
        val lines = "0 1\n${FREE}2 2\n${used(pdf.offsetOf(2))}${used(pdf.offsetOf(3))}"

        assertThat(count(pdf.bytes(pdf.table(lines, "/Size 2 /Root 1 0 R /Prev $first"))).objects).isEqualTo(4L)
    }

    /**
     * Un fichier hybride : les entrées de sa table, puis celles du flux que désigne `/XRefStm`. PdfBox les réunit en une
     * section, où la première entrée d'un numéro reste (`XrefTrailerResolver.setXRef`) : la passe compte large un objet
     * déclaré des deux côtés, ce que ne font pas les producteurs, dont le flux ne déclare que les objets compressés.
     */
    @Test
    fun `follows the XRefStm of a hybrid file and adds its entries to those of the table`() {
        val file = HandWrittenPdf()
            .put(1, CATALOG)
            .putStream(2, mapOf(3 to "<< >>", 4 to "<< >>", 5 to "<< >>"))
            .write(File(folder, "hybride.pdf"), HandWrittenPdf.Table.HYBRID)

        // La table : 1, 2 et le flux de références (6) ; le flux : les mêmes, et les trois membres du flux 2.
        assertThat(count(file.readBytes()).objects).isEqualTo(3L + 6)
    }

    /**
     * Un flux de références, sans filtre, en Flate, avec un prédicteur PNG ou TIFF : décodé, il désigne le flux d'objets
     * 2, dont le `/N` fait le compte. Deux de ses lignes le portent, la position du flux 2 et l'entrée qui le désigne :
     * mal décodée, l'une ou l'autre ne le désignerait pas. En PNG, chaque ligne a un autre filtre, et chaque filtre passe
     * tour à tour sur chacune.
     */
    @Test
    fun `reads a cross-reference stream whatever the encoding producers write`() {
        val predicted = "/Filter /FlateDecode /DecodeParms << /Predictor 12 /Columns 4 >>"
        val encodings = listOf(
            "" to { rows: ByteArray -> rows },
            "/Filter /FlateDecode" to { rows: ByteArray -> deflated(rows) },
            "/Filter [/FlateDecode] /DecodeParms [<< /Predictor 2 /Columns 4 >>]" to { rows: ByteArray -> deflated(tiff(rows)) },
        ) + (0 until PNG_FILTERS).map { first -> predicted to { rows: ByteArray -> deflated(png(rows, first)) } }

        for ((filter, encode) in encodings) {
            val pdf = Pdf().obj(1, CATALOG).stream(2, "/Type /ObjStm /N 40 /First 0", ByteArray(0))
            val rows = row(0, 0, FREE_GENERATION) + row(1, pdf.offsetOf(1)) + row(1, pdf.offsetOf(2)) +
                row(1, pdf.position) + row(2, 2, 0)
            pdf.stream(3, "/Type /XRef /Size 5 /W [1 2 1] /Root 1 0 R $filter", encode(rows))

            assertThat(count(pdf.bytes(pdf.offsetOf(3))).objects).isEqualTo(40L)
        }
    }

    /**
     * `FlateFilter` saute les deux octets de l'en-tête zlib sans les lire, puis décode le Deflate brut (bytecode relu,
     * D-061, E4) : un en-tête que zlib refuse ne cache pas à la passe le flux d'objets que PdfBox lit.
     */
    @Test
    fun `skips the zlib header unread, as PdfBox does`() {
        val pdf = Pdf().obj(1, CATALOG).stream(2, "/Type /ObjStm /N 40 /First 0", ByteArray(0))
        val rows = row(0, 0, FREE_GENERATION) + row(1, pdf.offsetOf(1)) + row(1, pdf.offsetOf(2)) +
            row(1, pdf.position) + row(2, 2, 0)
        val headerless = deflated(rows).also { it.fill(0, toIndex = ZLIB_HEADER) }
        pdf.stream(3, "/Type /XRef /Size 5 /W [1 2 1] /Root 1 0 R /Filter /FlateDecode", headerless)

        assertThat(count(pdf.bytes(pdf.offsetOf(3))).objects).isEqualTo(40L)
    }

    /**
     * Les paramètres du filtre, lus comme `Filter.getDecodeParams` (bytecode relu ; D-060, R3 de F1 à F4) : la forme
     * dans `/F`, sinon `/Filter` ; les paramètres dans `/DP`, sinon `/DecodeParms` ; un nom et un dictionnaire, ou deux
     * tableaux, sinon aucun paramètre. Les mêmes lignes, codées par le prédicteur PNG : lues avec lui, elles désignent
     * le flux d'objets de 40 membres ; sans lui, elles comptent ce que compte ce flux lu sans paramètres.
     */
    @Test
    fun `reads the parameters of the filter as PdfBox does`() {
        val predictor = "<< /Predictor 12 /Columns 4 >>"
        val none = "<< /Predictor 1 >>"
        val unpredicted = predictedRowsCount("/Filter /FlateDecode")
        val applied = listOf(
            "/Filter /FlateDecode /DP $predictor",
            "/Filter /FlateDecode /DP $predictor /DecodeParms $none",
            "/F /FlateDecode /Filter [/FlateDecode] /DecodeParms $predictor",
        )
        val ignored = listOf(
            "/Filter [/FlateDecode] /DecodeParms $predictor",
            "/Filter /FlateDecode /DecodeParms [$predictor]",
            "/Filter /FlateDecode /DP $none /DecodeParms $predictor",
            "/F [/FlateDecode] /Filter /FlateDecode /DecodeParms $predictor",
        )

        assertThat(unpredicted).isNotEqualTo(40L)
        assertThat(applied.associateWith(::predictedRowsCount)).containsExactlyEntriesIn(applied.associateWith { 40L })
        assertThat(ignored.associateWith(::predictedRowsCount)).containsExactlyEntriesIn(ignored.associateWith { unpredicted })
    }

    /** Le compte d'un flux de références de [filter] dont les lignes sont codées par le prédicteur PNG. */
    private fun predictedRowsCount(filter: String): Long {
        val pdf = Pdf().obj(1, CATALOG).stream(2, "/Type /ObjStm /N 40 /First 0", ByteArray(0))
        val rows = row(0, 0, FREE_GENERATION) + row(1, pdf.offsetOf(1)) + row(1, pdf.offsetOf(2)) +
            row(1, pdf.position) + row(2, 2, 0)
        pdf.stream(3, "/Type /XRef /Size 5 /W [1 2 1] /Root 1 0 R $filter", deflated(png(rows, first = 0)))
        return count(pdf.bytes(pdf.offsetOf(3))).objects
    }

    /**
     * Un flux d'objets compte une fois, quel que soit le nombre de ses membres que la table cite ; un flux que la table
     * cite sans le placer, ou qu'aucun membre ne désigne, ne compte pas.
     */
    @Test
    fun `counts the members of each object stream once, by its N`() {
        val pdf = Pdf().obj(1, CATALOG)
            .stream(2, "/Type /ObjStm /N 7 /First 0", ByteArray(0))
            .stream(3, "/Type /ObjStm /N 11 /First 0", ByteArray(0))
            .stream(4, "/Type /ObjStm /N 13 /First 0", ByteArray(0))
        val rows = row(0, 0, FREE_GENERATION) + (1..4).map { row(1, pdf.offsetOf(it)) }.reduce { all, each -> all + each } +
            row(2, 2, 0) + row(2, 2, 1) + row(2, 2, 2) + row(2, 3, 0) + row(2, 99, 0) + row(1, pdf.position)
        pdf.stream(10, "/Type /XRef /Size 11 /W [1 2 1] /Root 1 0 R", rows)

        assertThat(count(pdf.bytes(pdf.offsetOf(10))).objects).isEqualTo(7L + 11)
    }

    /**
     * Le `/N` tel que `COSStream.getInt` le donne : tronqué à un `int`, et 0 s'il en sort négatif, PdfBox refusant
     * alors le flux. Une référence ou un réel comptent 0. L'autre flux d'objets du fichier en déclare 10.
     */
    @Test
    fun `reads N as PdfBox does, a direct integer cut to an int`() {
        val counts = listOf("7", "4294967303", "-4", "4294967295", "9 0 R", "7.0").associateWith { declared ->
            val pdf = Pdf().obj(1, CATALOG)
                .stream(2, "/Type /ObjStm /N $declared /First 0", ByteArray(0))
                .stream(3, "/Type /ObjStm /N 10 /First 0", ByteArray(0))
            val rows = row(0, 0, FREE_GENERATION) + row(1, pdf.offsetOf(1)) + row(1, pdf.offsetOf(2)) +
                row(1, pdf.offsetOf(3)) + row(2, 2, 0) + row(2, 3, 0) + row(1, pdf.position)
            pdf.stream(6, "/Type /XRef /Size 7 /W [1 2 1] /Root 1 0 R", rows)
            count(pdf.bytes(pdf.offsetOf(6))).objects
        }

        assertThat(counts)
            .containsExactly("7", 17L, "4294967303", 17L, "-4", 10L, "4294967295", 10L, "9 0 R", 10L, "7.0", 10L)
    }

    /**
     * Un champ de 8 octets dont le bit fort est mis donne une position négative (D-061, E4) : la passe la lit hors du
     * fichier, comme une position au-delà de sa fin. Le flux d'objets qu'elle désigne ne déclare rien.
     */
    @Test
    fun `a position past the sign bit lies outside the file`() {
        fun wide(type: Int, field: Long, second: Int = 0) =
            byteArrayOf(type.toByte()) + ByteBuffer.allocate(Long.SIZE_BYTES).putLong(field).array() + second.toByte()
        val pdf = Pdf().obj(1, CATALOG)
        val rows = wide(0, 0, FREE_GENERATION) + wide(1, pdf.offsetOf(1).toLong()) + wide(1, Long.MIN_VALUE + 9) +
            wide(2, 2) + wide(1, pdf.position.toLong())
        pdf.stream(4, "/Type /XRef /Size 5 /W [1 8 1] /Root 1 0 R", rows)

        assertThat(count(pdf.bytes(pdf.offsetOf(4))).objects).isEqualTo(5L)
    }

    /** Le flux d'objets se lit là où la section la plus récente le place : son `/N` est celui de sa dernière version. */
    @Test
    fun `reads an object stream where the newest section puts it`() {
        val pdf = Pdf().obj(1, CATALOG).stream(2, "/Type /ObjStm /N 4 /First 0", ByteArray(0))
        val older = row(0, 0, FREE_GENERATION) + row(1, pdf.offsetOf(1)) + row(1, pdf.offsetOf(2)) +
            row(1, pdf.position) + row(2, 2, 0)
        pdf.stream(3, "/Type /XRef /Size 5 /W [1 2 1] /Root 1 0 R", older)
        pdf.stream(2, "/Type /ObjStm /N 9 /First 0", ByteArray(0))
        val newer = row(1, pdf.offsetOf(2)) + row(1, pdf.position)
        pdf.stream(5, "/Type /XRef /Size 6 /Index [2 1 5 1] /W [1 2 1] /Root 1 0 R /Prev ${pdf.offsetOf(3)}", newer)

        assertThat(count(pdf.bytes(pdf.offsetOf(5))).objects).isEqualTo(9L)
    }

    /**
     * Un ajout hybride : sa table, puis le flux de son `/XRefStm`, puis la section de son `/Prev`, comme PdfBox les lit.
     * Le flux de l'ajout place le flux d'objets 2 ailleurs que la section d'avant : c'est là qu'il se lit.
     */
    @Test
    fun `reads the XRefStm of a section before the section it follows`() {
        val pdf = Pdf().obj(1, CATALOG).stream(2, "/Type /ObjStm /N 4 /First 0", ByteArray(0))
        val older = pdf.table("0 3\n$FREE${used(pdf.offsetOf(1))}${used(pdf.offsetOf(2))}", "/Size 3 /Root 1 0 R")
        pdf.stream(2, "/Type /ObjStm /N 9 /First 0", ByteArray(0))
        val compressed = row(1, pdf.offsetOf(2)) + row(2, 2, 0) + row(1, pdf.position)
        pdf.stream(5, "/Type /XRef /Size 6 /Index [2 2 5 1] /W [1 2 1]", compressed)
        val newer = pdf.table("0 1\n$FREE", "/Size 6 /Root 1 0 R /Prev $older /XRefStm ${pdf.offsetOf(5)}")

        assertThat(count(pdf.bytes(newer)).objects).isEqualTo(9L)
    }

    /**
     * Des lignes de largeur nulle : `PDFXrefStreamParser` les lit toutes, chacune un objet écrit, tant que ses données
     * ne sont pas vides ; vides, il n'en lit aucune.
     */
    @Test
    fun `reads every zero-width row unless the data is empty`() {
        val full = Pdf().obj(1, CATALOG).stream(2, "/Type /XRef /Size 3 /Index [0 50] /W [0 0 0] /Root 1 0 R", ByteArray(1))
        val empty = Pdf().obj(1, CATALOG).stream(2, "/Type /XRef /Size 3 /Index [0 50] /W [0 0 0] /Root 1 0 R", ByteArray(0))

        assertThat(count(full.bytes(full.offsetOf(2))).objects).isEqualTo(50L)
        assertThat(count(empty.bytes(empty.offsetOf(2))).objects).isEqualTo(3L)
    }

    /**
     * Des données Flate coupées : les lignes décodées avant la coupure comptent, comme `FlateFilter` garde ce qu'il a
     * décodé. Un bloc stocké (sans compression) rend un octet décodé par octet lu, après ses 2 + 5 octets d'en-tête.
     */
    @Test
    fun `a cut Flate stream counts the rows decoded before the cut`() {
        val stored = deflated(List(ROWS) { row(1, 1) }.reduce { all, each -> all + each }, Deflater.NO_COMPRESSION)
        val cut = stored.copyOf(ZLIB_HEADER + STORED_HEADER + KEPT_ROWS * ROW_BYTES + 2)
        val pdf = Pdf().obj(1, CATALOG).stream(2, "/Type /XRef /Size 2 /Index [0 $ROWS] /W [1 2 1] /Filter /FlateDecode", cut)

        assertThat(count(pdf.bytes(pdf.offsetOf(2))).objects).isEqualTo(KEPT_ROWS.toLong())
    }

    /**
     * Un flux de références que la passe ne décode pas (un autre filtre ; des paramètres, une forme de filtre ou un
     * élément de paramètres indirects, que PdfBox suivrait) : la chaîne n'a pas de compte sûr, et seul compte le
     * `/Size`. Ses données, un octet en Flate, donneraient 50 entrées à qui les lirait.
     */
    @Test
    fun `does not follow a stream it does not decode, and keeps to its Size`() {
        val filters = listOf(
            "/Filter /LZWDecode",
            "/Filter [/FlateDecode /FlateDecode]",
            "/Filter /FlateDecode /DecodeParms 8 0 R",
            "/Filter /FlateDecode /F 9 0 R /DecodeParms << /Predictor 1 >>",
            "/Filter [/FlateDecode] /DecodeParms [8 0 R]",
        )

        for (filter in filters) {
            val pdf = Pdf().obj(1, CATALOG)
            pdf.stream(2, "/Type /XRef /Size 3 /Index [0 50] /W [0 0 0] /Root 1 0 R $filter", deflated(ByteArray(1)))

            assertThat(count(pdf.bytes(pdf.offsetOf(2))).objects).isEqualTo(3L)
        }
    }

    /** Le compte s'arrête dès qu'il dépasse son seuil : c'est un refus, de toute façon. */
    @Test
    fun `stops counting past its threshold`() {
        val pdf = Pdf().obj(1, CATALOG)
        val lines = "0 10\n" + used(pdf.offsetOf(1)).repeat(10)

        assertThat(count(pdf.bytes(pdf.table(lines, "/Size 1")), enough = 4).objects).isEqualTo(5L)
    }

    /** Une longue table s'annule : un point d'annulation toutes les 4 096 entrées lues. */
    @Test
    fun `offers a checkpoint every 4096 entries`() {
        val pdf = Pdf().obj(1, CATALOG)
        val lines = "0 10000\n" + used(pdf.offsetOf(1)).repeat(10_000)
        var checkpoints = 0

        ObjectCount.of(ArrayBytes(pdf.bytes(pdf.table(lines, "/Size 1"))), Long.MAX_VALUE, Long.MAX_VALUE) { checkpoints++ }

        assertThat(checkpoints).isEqualTo(2)
    }

    /** PdfBox réunit les trailers de toute la chaîne : un `/Encrypt` dans une section plus ancienne chiffre le fichier. */
    @Test
    fun `names the encryption of any section of the chain`() {
        fun twoSections(olderTrailer: String): ObjectCount {
            val pdf = Pdf().obj(1, CATALOG)
            val first = pdf.table("0 2\n$FREE${used(pdf.offsetOf(1))}", "/Size 2 /Root 1 0 R $olderTrailer")
            pdf.obj(1, CATALOG)
            return count(pdf.bytes(pdf.table("1 1\n${used(pdf.offsetOf(1))}", "/Size 2 /Root 1 0 R /Prev $first")))
        }

        assertThat(twoSections("/Encrypt 9 0 R").chain.namesEncryption).isTrue()
        assertThat(twoSections("").chain.namesEncryption).isFalse()
    }

    /**
     * Une chaîne cassée (un `/Prev` qui ne désigne rien) n'a pas de compte sûr : seul compte le `/Size` de sa dernière
     * section, et le chiffrement n'est pas dit.
     */
    @Test
    fun `a broken chain counts only the Size of its last section`() {
        val pdf = Pdf().obj(1, CATALOG)
        val lines = "0 10\n" + used(pdf.offsetOf(1)).repeat(10)
        val count = count(pdf.bytes(pdf.table(lines, "/Size 7 /Root 1 0 R /Prev 3")))

        assertThat(count.objects).isEqualTo(7L)
        assertThat(count.chain.namesEncryption).isNull()
    }

    /**
     * Les entrées de type 1 : au plus les objets écrits, dont les flux (D-060, décision 4). Une entrée `n` d'une table
     * classique compte, sauf à la position 0 ; une chaîne cassée n'en a pas de compte.
     */
    @Test
    fun `counts the entries of type 1, those that can be streams`() {
        val classic = Pdf().obj(1, CATALOG).obj(2, "<< >>")
        val lines = "0 4\n$FREE${used(classic.offsetOf(1))}${used(classic.offsetOf(2))}${used(0)}9 1\n${used(classic.offsetOf(2))}"
        val stream = Pdf().obj(1, CATALOG).stream(2, "/Type /ObjStm /N 1 /First 0", ByteArray(0))
        val rows = row(0, 0, FREE_GENERATION) + row(1, stream.offsetOf(1)) + row(1, stream.offsetOf(2)) +
            row(1, stream.position) + row(2, 2, 0)
        stream.stream(3, "/Type /XRef /Size 5 /W [1 2 1] /Root 1 0 R", rows)
        val broken = Pdf().obj(1, CATALOG)

        assertThat(count(classic.bytes(classic.table(lines, "/Size 10 /Root 1 0 R"))).filed).isEqualTo(3L)
        assertThat(count(stream.bytes(stream.offsetOf(3))).filed).isEqualTo(3L)
        assertThat(count(broken.bytes(broken.table("0 1\n$FREE", "/Size 1 /Prev 3"))).filed).isNull()
    }

    /**
     * Un flux d'entrées libres que le Flate fait grandir : le plafond d'objets ne le borne pas, la borne du décodage si.
     * La passe en lit jusqu'à sa borne ; un octet de plus, et elle s'arrête là, sans compte (D-060, décision 4).
     */
    @Test
    fun `decodes a cross-reference stream no further than its bound`() {
        val entries = "/Type /XRef /Size 3 /Index [0 $FREE_ROWS] /W [1 0 0] /Root 1 0 R /Filter /FlateDecode"
        val pdf = Pdf().obj(1, CATALOG).stream(2, entries, deflated(ByteArray(FREE_ROWS)))
        val bytes = pdf.bytes(pdf.offsetOf(2))

        val within = count(bytes, decodedBytes = FREE_ROWS.toLong())
        val beyond = count(bytes, decodedBytes = FREE_ROWS - 1L)

        assertThat(within.decodesTooMuch).isFalse()
        assertThat(within.filed).isEqualTo(0L)
        assertThat(beyond.decodesTooMuch).isTrue()
        assertThat(beyond.filed).isNull()
        assertThat(beyond.objects).isEqualTo(3L)
    }

    /**
     * La borne du décodage vaut pour toute la chaîne, pas pour chacun de ses flux (D-060, F3) : deux flux d'entrées
     * libres, chacun sous elle, la franchissent ensemble.
     */
    @Test
    fun `bounds the decoding of the whole chain, not of each stream`() {
        val entries = "/Type /XRef /Size 3 /Index [0 $FREE_ROWS] /W [1 0 0] /Root 1 0 R /Filter /FlateDecode"
        val pdf = Pdf().obj(1, CATALOG).stream(2, entries, deflated(ByteArray(FREE_ROWS)))
        pdf.stream(3, "$entries /Prev ${pdf.offsetOf(2)}", deflated(ByteArray(FREE_ROWS)))
        val bytes = pdf.bytes(pdf.offsetOf(3))

        assertThat(count(bytes, decodedBytes = 2L * FREE_ROWS).decodesTooMuch).isFalse()
        assertThat(count(bytes, decodedBytes = 2L * FREE_ROWS - 1).decodesTooMuch).isTrue()
    }

    private fun count(bytes: ByteArray, enough: Long = Long.MAX_VALUE, decodedBytes: Long = Long.MAX_VALUE): ObjectCount =
        ObjectCount.of(ArrayBytes(bytes), enough, decodedBytes) {}

    /** Un PDF écrit à la main, en Latin-1 : des objets, des tables, et la fin qui désigne l'une d'elles. */
    private class Pdf {
        private val text = StringBuilder("%PDF-1.7\n")
        private val offsets = HashMap<Int, Int>()

        /** La position de ce qui s'écrira ensuite. */
        val position: Int get() = text.length

        /** La position de la dernière version de l'objet [number]. */
        fun offsetOf(number: Int): Int = offsets.getValue(number)

        fun obj(number: Int, body: String) = apply {
            offsets[number] = text.length
            text.append("$number 0 obj\n$body\nendobj\n")
        }

        /** Le flux [number], de dictionnaire [entries] (sa longueur ajoutée) et de données [data]. */
        fun stream(number: Int, entries: String, data: ByteArray) =
            obj(number, "<< $entries /Length ${data.size} >>\nstream\n${String(data, Charsets.ISO_8859_1)}\nendstream")

        /** Une table classique de [lines], puis son trailer, qui porte [trailer] : sa position. */
        fun table(lines: String, trailer: String): Int {
            val start = text.length
            text.append("xref\n${lines}trailer\n<< $trailer >>\n")
            return start
        }

        /** Le fichier, que termine `startxref` [start]. */
        fun bytes(start: Int): ByteArray = "${text}startxref\n$start\n%%EOF\n".toByteArray(Charsets.ISO_8859_1)
    }

    private companion object {
        const val CATALOG = "<< /Type /Catalog >>"
        const val FREE = "0000000000 65535 f \n"
        const val FREE_GENERATION = 0xFF
        const val COLUMNS = 4
        const val PNG_FILTERS = 5
        const val ROW_BYTES = 4
        const val ROWS = 30
        const val KEPT_ROWS = 12
        const val FREE_ROWS = 1_000
        const val ZLIB_HEADER = 2
        const val STORED_HEADER = 5
        const val BYTE = 0xFF

        /** Une entrée `n` de table classique, à la position [offset]. */
        fun used(offset: Int) = "%010d 00000 n \n".format(offset)

        /** Une ligne de flux de références, `/W [1 2 1]`. */
        fun row(type: Int, field: Int, second: Int = 0) =
            byteArrayOf(type.toByte(), (field shr 8).toByte(), field.toByte(), second.toByte())

        /**
         * [rows] codées par le prédicteur PNG (ISO 32000-1 §7.4.4.4), chaque ligne par un autre filtre, de 0 à 4 : la
         * première par [first], la suivante par celui d'après.
         */
        fun png(rows: ByteArray, first: Int): ByteArray {
            val encoded = ByteArrayOutputStream()
            var above = ByteArray(COLUMNS)
            for ((index, start) in (rows.indices step COLUMNS).withIndex()) {
                val row = rows.copyOfRange(start, start + COLUMNS)
                val tag = (first + index) % PNG_FILTERS
                encoded.write(tag)
                for (at in row.indices) {
                    val left = if (at > 0) row[at - 1].toInt() and BYTE else 0
                    val up = above[at].toInt() and BYTE
                    val upLeft = if (at > 0) above[at - 1].toInt() and BYTE else 0
                    val predicted = when (tag) {
                        1 -> left
                        2 -> up
                        3 -> (left + up) / 2
                        4 -> paeth(left, up, upLeft)
                        else -> 0
                    }
                    encoded.write(((row[at].toInt() and BYTE) - predicted) and BYTE)
                }
                above = row
            }
            return encoded.toByteArray()
        }

        /** [rows] codées par le prédicteur TIFF 2 à 8 bits : chaque octet moins celui de sa gauche. */
        fun tiff(rows: ByteArray): ByteArray = ByteArray(rows.size) { at ->
            val left = if (at % COLUMNS > 0) rows[at - 1].toInt() else 0
            (rows[at] - left).toByte()
        }

        fun paeth(left: Int, up: Int, upLeft: Int): Int {
            val estimate = left + up - upLeft
            val toLeft = kotlin.math.abs(estimate - left)
            val toUp = kotlin.math.abs(estimate - up)
            val toUpLeft = kotlin.math.abs(estimate - upLeft)
            return when {
                toLeft <= toUp && toLeft <= toUpLeft -> left
                toUp <= toUpLeft -> up
                else -> upLeft
            }
        }
    }
}
