package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.io.RandomAccessRead
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.min

/**
 * Les lectures de PdfBox dans un fichier que `:pdf` a reçu en descripteur : des lectures POSITIONNELLES (`pread`), par
 * une page de [PAGE] octets. Jamais la position propre du descripteur, que partage un double ; jamais une lecture de
 * la taille que demande PdfBox (un tampon du tas passé à un canal transite par un tampon direct de sa taille, que le
 * fil garde). Le lecteur de fichiers de PdfBox veut un chemin, et son lecteur de flux recopie tout le fichier d'abord.
 *
 * Recopié de Read Files Tech (`data/viewer/pdf/ChannelRandomAccess.kt`, commit 3f474a8, D-016). Ajouté : [checkpoint]
 * à chaque page chargée, pour que les longues lectures de PdfBox s'annulent (docs/03-ARCHITECTURE.md §3) ; il lève une
 * exception qui n'hérite pas d'`IOException`, que PdfBox rattraperait. Et chaque lecture du descripteur passe par
 * [reads], qui en retient l'erreur : PdfBox ne la fera pas passer pour un fichier abîmé (§7).
 */
// TooManyFunctions : le RandomAccessRead de PdfBox, douze méthodes à écrire, et la page par laquelle elles lisent.
@Suppress("TooManyFunctions")
internal class ChannelRandomAccess(
    private val channel: FileChannel,
    private val reads: ChannelReads,
    private val checkpoint: () -> Unit,
) : RandomAccessRead {
    private val length = reads.of { channel.size() }
    private val page: ByteBuffer = ByteBuffer.allocate(PAGE)
    private var pageStart = -1L
    private var pageLength = 0
    private var position = 0L
    private var closed = false

    override fun read(): Int {
        if (!fill()) return -1
        return page.get((position++ - pageStart).toInt()).toInt() and BYTE
    }

    override fun read(b: ByteArray): Int = read(b, 0, b.size)

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        var done = 0
        while (done < len && fill()) {
            val at = (position - pageStart).toInt()
            val count = min(len - done, pageLength - at)
            System.arraycopy(page.array(), at, b, off + done, count)
            position += count
            done += count
        }
        return if (done == 0) -1 else done
    }

    override fun getPosition(): Long = position

    override fun seek(position: Long) {
        checkOpen()
        if (position < 0) throw IOException("seek to $position")
        this.position = position
    }

    override fun length(): Long = length

    override fun isClosed(): Boolean = closed

    override fun peek(): Int = read().also { if (it != -1) position-- }

    override fun rewind(bytes: Int) = seek(position - bytes)

    override fun readFully(length: Int): ByteArray {
        val bytes = ByteArray(length)
        var done = 0
        while (done < length) {
            val count = read(bytes, done, length - done)
            if (count < 0) throw EOFException("$length bytes asked at ${position - done}, $done left")
            done += count
        }
        return bytes
    }

    override fun isEOF(): Boolean = peek() == -1

    override fun available(): Int = (length - position).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

    /** Ferme le canal : PdfBox ferme sa source avec son document. */
    override fun close() {
        closed = true
        channel.close()
    }

    /** La page qui porte [position] est chargée ; faux à la fin du fichier. */
    private fun fill(): Boolean {
        checkOpen()
        if (position < length && (position < pageStart || position >= pageStart + pageLength)) {
            checkpoint()
            pageStart = position - position % PAGE
            page.clear()
            do {
                val read = reads.of { channel.read(page, pageStart + page.position()) }
            } while (read >= 0 && page.hasRemaining())
            pageLength = page.position()
        }
        // Un fichier raccourci depuis son ouverture finit où finissent ses octets.
        return position < length && position < pageStart + pageLength
    }

    private fun checkOpen() {
        if (closed) throw IOException("closed")
    }

    private companion object {
        const val PAGE = 4096
        const val BYTE = 0xFF
    }
}
