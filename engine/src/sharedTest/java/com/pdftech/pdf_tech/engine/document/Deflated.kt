package com.pdftech.pdf_tech.engine.document

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** [bytes] compressés par Flate (zlib), au niveau [level] : les flux des PDF écrits à la main par les tests. */
internal fun deflated(bytes: ByteArray, level: Int = Deflater.DEFAULT_COMPRESSION): ByteArray =
    deflated(level) { it.write(bytes) }

/** Ce qu'écrit [write], compressé par Flate au fil de l'écriture : seul le résultat est tenu en mémoire. */
internal fun deflated(level: Int = Deflater.DEFAULT_COMPRESSION, write: (OutputStream) -> Unit): ByteArray {
    val deflater = Deflater(level)
    try {
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out, deflater).use(write)
        return out.toByteArray()
    } finally {
        deflater.end()
    }
}
