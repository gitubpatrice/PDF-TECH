package com.pdftech.pdf_tech.engine.document

/**
 * Des octets en mémoire : les données décodées d'un flux d'objets ([ObjectDefinitions]), ou le fichier d'un essai. Une
 * position négative lève, comme `FileChannel.read` du vrai fichier ; tronquée en `Int`, elle se lirait ailleurs dans
 * le fichier, et cacherait ce que D6 corrige (D-061, E4).
 */
internal class ArrayBytes(private val bytes: ByteArray) : ByteSource {
    override val length: Long get() = bytes.size.toLong()

    override fun read(offset: Long, size: Int): ByteArray {
        require(offset >= 0) { "position négative : $offset" }
        val start = Math.toIntExact(offset)
        return bytes.copyOfRange(start, start + size)
    }
}
