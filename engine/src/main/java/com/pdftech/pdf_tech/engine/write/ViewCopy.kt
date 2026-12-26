package com.pdftech.pdf_tech.engine.write

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.pdftech.pdf_tech.engine.document.closeQuietly
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.IOException

/**
 * Un document que `:pdf` écrit pour PdfRenderer, sans nom sur le disque : la copie réécrite d'une session de la visionneuse
 * (D-062, B.5.3, point 5), ou le calque des annotations d'une page (D.4.3). [writer] l'écrit ; [reader], en lecture seule,
 * va à PdfRenderer (le `dup` d'un descripteur en écriture en garderait le mode et la position). Ce sont deux ouvertures du
 * même fichier, dont le nom est effacé avant toute écriture : aucun processus ne l'ouvre par son chemin, et la fermeture de
 * ses descripteurs la libère, toute mort du processus aussi.
 * [close] ferme ceux qui restent ouverts.
 */
internal class ViewCopy private constructor(
    val writer: ParcelFileDescriptor,
    val reader: ParcelFileDescriptor,
) : Closeable {
    override fun close() {
        writer.closeQuietly()
        reader.closeQuietly()
    }

    companion object {
        /** Le nom de la copie, le temps de l'ouvrir deux fois : dans un dossier vidé avant elle. */
        private const val NAME = "copie"

        // Les valeurs d'`OsConstants` se lisent à l'exécution : ce ne sont pas des constantes de compilation.
        private val CREATE_FLAGS = OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW or OsConstants.O_RDWR
        private val READ_FLAGS = OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW
        private val OWNER_ONLY = OsConstants.S_IRUSR or OsConstants.S_IWUSR

        /**
         * La copie, créée dans [directory] (`view/` de l'espace) : de façon exclusive et sans suivre de lien (un lien
         * ou un reste à sa place la fait échouer, sans rien écrire dans ce qu'il désigne), rouverte en lecture seule,
         * les deux ouvertures vérifiées sur le même fichier, puis son nom effacé. Un échec ferme les deux ouvertures ; il
         * laisse au plus un fichier vide, que la création suivante efface ([Workspace.viewCopy]).
         *
         * @throws IOException elle ne se crée pas, ne se rouvre pas sur le même fichier, ou son nom ne s'efface pas.
         */
        fun createIn(directory: File): ViewCopy {
            val path = File(directory, NAME).path
            val opened = mutableListOf<FileDescriptor>()
            try {
                val writing = errno { Os.open(path, CREATE_FLAGS, OWNER_ONLY) }.also(opened::add)
                val reading = errno { Os.open(path, READ_FLAGS, 0) }.also(opened::add)
                val written = errno { Os.fstat(writing) }
                val read = errno { Os.fstat(reading) }
                if (written.st_dev != read.st_dev || written.st_ino != read.st_ino) {
                    throw IOException("copie rouverte sur un autre fichier")
                }
                // `remove` (`unlink` pour un fichier) lève s'il n'efface pas : revenu, le nom n'existe plus, et rien
                // n'est encore écrit.
                errno { Os.remove(path) }
                val writer = ParcelFileDescriptor.dup(writing)
                try {
                    return ViewCopy(writer, ParcelFileDescriptor.dup(reading))
                } catch (failed: IOException) {
                    writer.closeQuietly()
                    throw failed
                }
            } finally {
                // Les `dup` gardent le fichier ouvert ; ces ouvertures-ci ne servent plus.
                opened.forEach(::closeOpened)
            }
        }

        private fun closeOpened(descriptor: FileDescriptor) {
            try {
                Os.close(descriptor)
            } catch (expected: ErrnoException) {
                // Une fermeture refusée : il n'y a rien d'autre à en faire.
            }
        }

        private inline fun <T> errno(call: () -> T): T = try {
            call()
        } catch (failed: ErrnoException) {
            throw IOException(failed)
        }
    }
}
