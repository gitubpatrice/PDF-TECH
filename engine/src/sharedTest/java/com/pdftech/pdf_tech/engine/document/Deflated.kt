package com.pdftech.pdf_tech.engine.document

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** [bytes] compressés par Flate (zlib), au niveau [level] : les flux des PDF écrits à la main par les tests. */
internal fun deflated(bytes: ByteArray, level: Int = Deflater.DEFAULT_COMPRESSION): ByteArray =
    ByteArrayOutputStream().also { out -> DeflaterOutputStream(out, Deflater(level)).use { it.write(bytes) } }.toByteArray()
