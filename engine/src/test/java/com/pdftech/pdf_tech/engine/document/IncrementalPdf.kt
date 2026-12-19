package com.pdftech.pdf_tech.engine.document

/**
 * Un PDF écrit à la main, ajout par ajout, en Latin-1 : des objets, des tables, et la fin qui désigne l'une d'elles. Plus
 * bas que [HandWrittenPdf], qui écrit un fichier entier d'un coup : chaque section, ses entrées et son trailer s'écrivent
 * ici tels quels, pour les chaînes qu'aucun producteur n'écrit et les ajouts qui redéfinissent un objet.
 */
internal class IncrementalPdf {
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

    companion object {
        /** L'entrée libre d'une table classique, en tête de la première sous-section. */
        const val FREE = "0000000000 65535 f \n"

        /** Une entrée `n` de table classique, à la position [offset]. */
        fun used(offset: Int) = "%010d 00000 n \n".format(offset)

        /** Une ligne de flux de références, `/W [1 2 1]`. */
        fun row(type: Int, field: Int, second: Int = 0) =
            byteArrayOf(type.toByte(), (field shr 8).toByte(), field.toByte(), second.toByte())
    }
}
