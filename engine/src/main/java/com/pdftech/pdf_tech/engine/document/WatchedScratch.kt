package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.io.RandomAccess
import com.tom_roush.pdfbox.io.ScratchFile
import java.io.IOException
import java.io.InputStream

/**
 * La mémoire de travail de PdfBox pour un document, surveillée (D-059) : chacun de ses tampons note un manque de place,
 * et le relève en [DiskFullException]. Un manque de place, c'est le plafond du débordement atteint ([PdfMemory]), ou
 * un disque plein ([meansDiskFull]).
 *
 * PdfBox tolérant avale les `IOException` d'un flux d'objets (`COSParser.parseObjectStream`, relu par `javap`) : un
 * document s'ouvrirait alors incomplet, ses objets à `null`. Le manque reste noté ici, et [checkRoom] le relève après
 * coup, quoi que PdfBox en ait fait. Les deux `createBuffer` sont les seules portes vers les pages de `ScratchFile`
 * (`ScratchFileBuffer` n'est construit qu'en elles ; `COSStream`, `COSInputStream`, `COSOutputStream` et `PDDocument`
 * les appellent).
 */
internal class WatchedScratch(memory: PdfMemory) : ScratchFile(memory.setting) {
    /** Le premier manque de place d'un tampon, même avalé par PdfBox ; nul s'il n'y en a pas eu. */
    private var shortage: IOException? = null

    override fun createBuffer(): RandomAccess = Buffer(watching { super.createBuffer() }, this)

    override fun createBuffer(input: InputStream): RandomAccess = Buffer(watching { super.createBuffer(input) }, this)

    /**
     * Relève le premier manque de place depuis la création : ce que PdfBox a fait d'un tampon qui n'a pas tenu ne vaut
     * rien, même s'il ne l'a pas dit.
     *
     * @throws DiskFullException un tampon a manqué de place.
     */
    fun checkRoom() {
        shortage?.let { throw DiskFullException(it) }
    }

    /** [failure], s'il dit la place manquante : noté, et relevé en [DiskFullException] ; sinon relevé tel quel. */
    private fun raise(failure: IOException): Nothing {
        if (!failure.meansDiskFull() && failure.message != SCRATCH_FULL) throw failure
        if (shortage == null) shortage = failure
        throw DiskFullException(failure)
    }

    private inline fun <T> watching(operation: () -> T): T = try {
        operation()
    } catch (failure: IOException) {
        raise(failure)
    }

    /**
     * Un tampon de PdfBox, dont toute opération peut écrire une page : une lecture ou un déplacement aussi, qui
     * vident la page modifiée qu'ils quittent (`ScratchFileBuffer`).
     */
    // TooManyFunctions : l'interface `RandomAccess` de PdfBox, déléguée méthode par méthode.
    @Suppress("TooManyFunctions")
    private class Buffer(private val buffer: RandomAccess, private val scratch: WatchedScratch) : RandomAccess {
        override fun read(): Int = watching { buffer.read() }

        override fun read(bytes: ByteArray): Int = watching { buffer.read(bytes) }

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
            watching { buffer.read(bytes, offset, length) }

        override fun getPosition(): Long = watching { buffer.position }

        override fun seek(position: Long) = watching { buffer.seek(position) }

        override fun length(): Long = watching { buffer.length() }

        override fun isClosed(): Boolean = buffer.isClosed

        override fun peek(): Int = watching { buffer.peek() }

        override fun rewind(bytes: Int) = watching { buffer.rewind(bytes) }

        override fun readFully(length: Int): ByteArray = watching { buffer.readFully(length) }

        override fun isEOF(): Boolean = watching { buffer.isEOF }

        override fun available(): Int = watching { buffer.available() }

        override fun write(byte: Int) = watching { buffer.write(byte) }

        override fun write(bytes: ByteArray) = watching { buffer.write(bytes) }

        override fun write(bytes: ByteArray, offset: Int, length: Int) = watching { buffer.write(bytes, offset, length) }

        override fun clear() = watching { buffer.clear() }

        override fun close() = watching { buffer.close() }

        private inline fun <T> watching(operation: () -> T): T = try {
            operation()
        } catch (failure: IOException) {
            scratch.raise(failure)
        }
    }

    private companion object {
        /** L'erreur de `ScratchFile.getNewPage` au plafond, la seule de ce message (PdfBox-Android 2.0.27, `javap`). */
        const val SCRATCH_FULL = "Maximum allowed scratch file memory exceeded."
    }
}
