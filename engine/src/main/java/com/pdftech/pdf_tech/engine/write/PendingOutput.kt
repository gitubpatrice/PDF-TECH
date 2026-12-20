package com.pdftech.pdf_tech.engine.write

import com.pdftech.pdf_tech.engine.contract.OutputFile
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Une sortie en cours d'écriture (D-057) : [part], `.nom.part` dans `out/`, ouvert en troncature (un `.part` laissé
 * par un essai précédent ne se prolonge pas), et nommé [target] seulement par [commit]. Pas de `fsync` : c'est un
 * brouillon, qu'un arrêt brutal laisse à la purge ; la durabilité se paie une fois, à la destination (§6).
 *
 * Fermée sans [commit] (un échec, une annulation), elle s'efface : une sortie à moitié écrite n'a jamais son nom.
 * Le flux passe par `FileOutputStream`, dont l'`IOException` porte l'`ErrnoException` du disque plein (`IoBridge`).
 * Il est borné à [limitBytes] octets, la place que le plan a faite pour elle, et appelle [checkpoint] avant chaque
 * écriture ([BoundedOutput]), avant le tampon.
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
        BoundedOutput(BufferedOutputStream(FileOutputStream(part), BUFFER_BYTES), limitBytes, checkpoint)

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

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
    }
}
