package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.io.RandomAccess
import com.tom_roush.pdfbox.io.ScratchFile
import java.io.IOException
import java.io.InputStream

/**
 * La mémoire de travail de PdfBox pour un document, surveillée (D-059, D-060 décision 4) : chacun de ses tampons note
 * un manque, et le relève nommé d'après ce qui l'a borné.
 * - Un disque plein ([meansDiskFull]) : [DiskFullException], quel que soit le plafond.
 * - Le plafond de [PdfMemory] atteint : [TooLargeException] si c'est son plafond relatif qui borne
 *   ([PdfMemory.ceilingBinds]), un refus ; sinon [DiskFullException], la place.
 *
 * PdfBox tolérant avale les `IOException` d'un flux d'objets (`COSParser.parseObjectStream`, relu par `javap`) : un
 * document s'ouvrirait alors incomplet, ses objets à `null`. Le manque reste noté ici, et [checkRoom] le relève après
 * coup, quoi que PdfBox en ait fait. Les deux `createBuffer` sont les seules portes vers les pages de `ScratchFile`
 * (`ScratchFileBuffer` n'est construit qu'en elles ; `COSStream`, `COSInputStream`, `COSOutputStream` et `PDDocument`
 * les appellent).
 *
 * [checkpoint] se lit à chaque écriture : PdfBox décode un flux d'un seul bloc, dans un tampon, sans autre point où
 * s'annuler (D-062, D.2.1).
 */
internal class WatchedScratch(
    private val memory: PdfMemory,
    private val checkpoint: () -> Unit,
) : ScratchFile(memory.setting) {
    /** Le manque d'un tampon, nommé, même avalé par PdfBox : le premier, ou le premier disque plein. */
    private var shortage: IOException? = null

    // Les opérations en cours, l'une dans l'autre, et les tampons ouverts depuis la première.
    private var operations = 0
    private val opened = ArrayList<Buffer>()

    override fun createBuffer(): RandomAccess = watched(watching { super.createBuffer() })

    override fun createBuffer(input: InputStream): RandomAccess = watched(watching { super.createBuffer(input) })

    /**
     * [operation] lit le document ouvert sans rien y créer qui dure (D-062, D.2.1) : à sa fin, les tampons qu'elle a
     * ouverts et laissés se ferment. PdfBox attend sinon le ramasse-miettes pour ceux d'un contenu lu, d'une chaîne de
     * filtres ou d'un décodage raté, et un formulaire dessiné mille fois remplirait la mémoire de travail.
     *
     * Une opération peut en contenir d'autres. À la fin de la première, le dépassement du plafond s'oublie : il ne
     * disait que ce qu'elle lisait. Un disque plein reste noté.
     */
    fun <T> operation(operation: () -> T): T {
        val before = opened.size
        operations++
        try {
            return operation()
        } finally {
            operations--
            while (opened.size > before) closeTogether(opened.removeAt(opened.lastIndex))
            if (operations == 0 && shortage is TooLargeException) shortage = null
        }
    }

    /**
     * Relève le premier manque depuis la création : ce que PdfBox a fait d'un tampon qui n'a pas tenu ne vaut rien,
     * même s'il ne l'a pas dit.
     *
     * @throws DiskFullException un tampon a manqué de place sur le disque.
     * @throws TooLargeException un tampon a porté la mémoire de travail au-delà de son plafond relatif.
     */
    fun checkRoom() {
        shortage?.let { throw it }
    }

    private fun watched(buffer: RandomAccess) = Buffer(buffer, this).also { if (operations > 0) opened += it }

    /**
     * [failure], s'il dit un manque : noté, et relevé nommé ; sinon relevé tel quel. Le plafond atteint pendant une
     * opération est toujours un dépassement, même si c'est la place qui borne : ses tampons rendus, la suivante peut
     * tenir.
     */
    private fun raise(failure: IOException): Nothing {
        val named = when {
            failure.meansDiskFull() -> DiskFullException(failure)
            failure.message != SCRATCH_FULL -> throw failure
            memory.ceilingBinds || operations > 0 -> TooLargeException(memory.ceiling.exceeded, failure)
            else -> DiskFullException(failure)
        }
        if (shortage == null || (named is DiskFullException && shortage is TooLargeException)) shortage = named
        throw named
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

        override fun write(byte: Int) = writing { buffer.write(byte) }

        override fun write(bytes: ByteArray) = writing { buffer.write(bytes) }

        override fun write(bytes: ByteArray, offset: Int, length: Int) = writing { buffer.write(bytes, offset, length) }

        override fun clear() = watching { buffer.clear() }

        override fun close() = watching { buffer.close() }

        private inline fun writing(operation: () -> Unit) {
            scratch.checkpoint()
            watching(operation)
        }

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
