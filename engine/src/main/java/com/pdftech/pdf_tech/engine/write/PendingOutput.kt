package com.pdftech.pdf_tech.engine.write

import com.pdftech.pdf_tech.engine.contract.OutputFile
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Une sortie en cours d'écriture (D-057) : [part], `.nom.part` dans `out/`, ouvert en troncature (un `.part` laissé
 * par un essai précédent ne se prolonge pas), et nommé [target] seulement par [commit]. Pas de `fsync` : c'est un
 * brouillon, qu'un arrêt brutal laisse à la purge ; la durabilité se paie une fois, à la destination (§6).
 *
 * Fermée sans [commit] (un échec, une annulation), elle s'efface : une sortie à moitié écrite n'a jamais son nom.
 * Le flux passe par `FileOutputStream`, dont l'`IOException` porte l'`ErrnoException` du disque plein (`IoBridge`).
 * Il n'écrit pas plus de [limitBytes] octets, la place que le plan a faite pour elle (R-20, D-059) : l'écriture qui
 * les dépasserait lève [OutputOverrunException], avant le tampon, donc sans rien en garder ni en écrire.
 * Il appelle [checkpoint] avant chaque écriture (§3) : un long enregistrement s'annule, même quand PdfBox, qui a lu
 * tous les objets avant, n'a plus rien à lire de l'entrée (une réécriture complète, D-061).
 */
internal class PendingOutput internal constructor(
    private val part: File,
    private val target: File,
    private val file: OutputFile,
    limitBytes: Long,
    checkpoint: () -> Unit,
) : Closeable {
    /** Le flux de la sortie. Celui qui l'écrit peut le fermer ; [commit] le ferme de toute façon. */
    val stream: OutputStream =
        Bounded(BufferedOutputStream(FileOutputStream(part), BUFFER_BYTES), limitBytes, checkpoint)

    private var committed = false

    /**
     * Nomme la sortie, d'un renommage dans `out/`, et la rend.
     *
     * @throws IOException le flux ne se vide pas (disque plein, place dépassée), ou le renommage échoue.
     */
    fun commit(): OutputFile {
        stream.close()
        if (!part.renameTo(target)) throw IOException("sortie impossible à nommer")
        committed = true
        return file
    }

    override fun close() {
        try {
            stream.close()
        } finally {
            if (!committed) part.delete()
        }
    }

    /** [output], qui refuse d'écrire au-delà de [limitBytes] octets en tout, et appelle [checkpoint] avant d'écrire. */
    private class Bounded(
        output: OutputStream,
        private val limitBytes: Long,
        private val checkpoint: () -> Unit,
    ) : FilterOutputStream(output) {
        private var written = 0L

        override fun write(byte: Int) {
            admit(1)
            out.write(byte)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            admit(length)
            out.write(bytes, offset, length)
        }

        /** Une écriture de [length] octets : annulée, la tâche s'arrête avant elle ; au-delà de la borne, aussi. */
        private fun admit(length: Int) {
            checkpoint()
            if (length > limitBytes - written) throw OutputOverrunException(limitBytes)
            written += length
        }
    }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
    }
}

/**
 * Une sortie a dépassé la place que le plan avait faite pour elle (D-059) : l'estimation du moteur ne la bornait pas.
 * C'est un défaut du moteur, l'échec `Internal`, jamais `StorageFull` : libérer de la place n'y changerait rien.
 */
internal class OutputOverrunException(limitBytes: Long) : IOException("sortie au-delà de $limitBytes octets")
