package com.pdftech.pdf_tech.engine.document

/** Des octets en mémoire : le fichier de chaque essai. */
internal class ArrayBytes(private val bytes: ByteArray) : ByteSource {
    override val length: Long get() = bytes.size.toLong()

    override fun read(offset: Long, size: Int): ByteArray = bytes.copyOfRange(offset.toInt(), offset.toInt() + size)
}
