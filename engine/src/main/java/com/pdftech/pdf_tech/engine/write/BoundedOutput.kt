package com.pdftech.pdf_tech.engine.write

import java.io.BufferedOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * [output], qui n'écrit pas plus de [limitBytes] octets en tout, la place faite pour lui (R-20, D-059), et appelle
 * [checkpoint] avant chaque écriture (§3). L'écriture qui dépasserait la borne lève [OutputOverrunException] avant
 * [output], donc sans rien en garder ni en écrire. Un long enregistrement s'annule ainsi, même quand PdfBox, qui a lu
 * tous les objets avant, n'a plus rien à lire de l'entrée (une réécriture complète, D-061). Une sortie de l'outil
 * ([PendingOutput]), la copie réécrite de la visionneuse (D-062, B.5.3) et le calque d'une page (D.4.3) l'emploient, avec
 * un tampon ([buffered]).
 */
internal class BoundedOutput(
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

    companion object {
        private const val BUFFER_BYTES = 64 * 1024

        /** [file] borné, derrière un tampon : PdfBox écrit par morceaux de quelques octets, chacun un appel au système. */
        fun buffered(file: OutputStream, limitBytes: Long, checkpoint: () -> Unit): BoundedOutput =
            BoundedOutput(BufferedOutputStream(file, BUFFER_BYTES), limitBytes, checkpoint)
    }
}

/**
 * Une sortie a dépassé la place faite pour elle (D-059) : l'estimation du moteur ne la bornait pas. C'est un défaut du
 * moteur, l'échec `Internal`, jamais `StorageFull` : libérer de la place n'y changerait rien.
 */
internal class OutputOverrunException(limitBytes: Long) : IOException("sortie au-delà de $limitBytes octets")
