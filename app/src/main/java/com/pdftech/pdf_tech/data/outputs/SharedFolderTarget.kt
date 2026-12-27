package com.pdftech.pdf_tech.data.outputs

import android.net.Uri
import android.os.CancellationSignal
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.pdftech.pdf_tech.data.files.FileNames
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.time.LocalDateTime

/**
 * [folder], un dossier du stockage partagé, par ses fichiers (D-063, E3) : Android 8 à 9, avec la permission d'y écrire. Une
 * sortie s'écrit dans un fichier caché, `.nom.<hasard>.part`, puis se renomme.
 *
 * Le renommage d'Android écrase sans le dire : le nom se réserve donc d'abord, par la création exclusive d'un fichier vide,
 * que le renommage remplace. Rien de l'utilisateur n'est écrasé, même créé au même instant.
 *
 * [uriOf] rend l'URI d'un fichier publié, [published] l'annonce aux autres applis (le scanner de médias).
 */
internal class SharedFolderTarget(
    private val folder: File,
    private val cancellation: CancellationSignal,
    private val now: () -> LocalDateTime,
    private val uriOf: (File) -> Uri,
    private val published: (File) -> Unit,
) : PublishTarget {
    override fun create(name: String, mimeType: String): Draft {
        make(folder)
        val part = File(folder, ".$name.${"%016x".format(RANDOM.nextLong())}.part")
        if (!reserve(part)) throw IOException("fichier de travail déjà là")
        return Part(part, name)
    }

    private inner class Part(private val part: File, override val name: String) : Draft {
        private var placed: File? = null

        override fun write(source: File) {
            FileOutputStream(part).use { target ->
                source.copyInto(target, cancellation)
                target.fd.sync()
            }
        }

        override fun finish(): PublishedFile {
            val target = FileNames.candidates(name, now()).map { File(folder, it) }.firstOrNull(::reserve)
                ?: throw NamesExhaustedException()
            placed = target
            try {
                Os.rename(part.path, target.path)
            } catch (failed: ErrnoException) {
                throw IOException(failed)
            }
            syncFolder()
            published(target)
            return PublishedFile(uriOf(target), target.name)
        }

        override fun remove(): Boolean = listOfNotNull(part, placed).onEach(File::delete).none(File::exists)
    }

    /** Crée [directory] et ses parents. `mkdirs` tairait pourquoi il échoue : un accès refusé passerait pour un dossier absent. */
    private fun make(directory: File) {
        if (directory.isDirectory) return
        directory.parentFile?.let(::make)
        try {
            Os.mkdir(directory.path, FOLDER_MODE)
        } catch (failed: ErrnoException) {
            if (failed.errno != OsConstants.EEXIST) throw IOException(failed)
        }
    }

    /** Vrai si [target] n'existait pas : il est à nous, vide. */
    private fun reserve(target: File): Boolean = try {
        Os.close(Os.open(target.path, CREATE_NEW, MODE))
        true
    } catch (taken: ErrnoException) {
        if (taken.errno != OsConstants.EEXIST) throw IOException(taken)
        false
    }

    /** Le nom tient alors à une coupure de courant ; un stockage partagé qui ne le permet pas s'en passe. */
    private fun syncFolder() {
        try {
            val directory = Os.open(folder.path, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(directory)
            } finally {
                Os.close(directory)
            }
        } catch (expected: ErrnoException) {
            // Au mieux.
        }
    }

    companion object {
        // 0660 et 0770, ce que le stockage partagé impose de toute façon.
        private const val MODE = 432
        private const val FOLDER_MODE = 504
        private val CREATE_NEW = OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY
        private val RANDOM = SecureRandom()
        private val WORKING = Regex("\\.(.+)\\.[0-9a-f]{16}\\.part")

        /** Les fichiers de travail qu'une mort a laissés dans [root] et ses dossiers. */
        fun workingFiles(root: File): List<File> =
            root.walkTopDown().maxDepth(2).filter { it.isFile && WORKING.matches(it.name) }.toList()

        /**
         * Efface le fichier de travail [part], et le nom qu'il avait réservé, s'il est resté vide : un fichier vide de ce
         * nom ne contient rien à perdre.
         */
        fun discard(part: File, now: LocalDateTime) {
            val name = WORKING.matchEntire(part.name)?.groupValues?.get(1) ?: return
            FileNames.candidates(name, now).map { File(part.parentFile, it) }
                .filter { it.isFile && it.length() == 0L }
                .forEach(File::delete)
            part.delete()
        }
    }
}
