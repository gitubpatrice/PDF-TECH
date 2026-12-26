package com.pdftech.pdf_tech.engine.service

import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import com.pdftech.pdf_tech.engine.document.InputReadException
import java.io.IOException

/**
 * L'état d'un fichier ouvert, autant que `fstat` le dise : sa taille, et sa date de modification ([seconds], et la
 * fraction [nanos] à partir de l'API 27, qui la donne). Deux états égaux ne prouvent pas un fichier resté le même : une
 * réécriture de même taille dans la même seconde (API 26), ou qui remet la date, ne se voit pas. C'est une détection au
 * mieux (D-062, « Précisions de C », C.1, point 4).
 */
internal data class FileStamp(private val size: Long, private val seconds: Long, private val nanos: Long) {
    companion object {
        /**
         * L'état de [file] à cet instant.
         *
         * @throws InputReadException il ne se lit pas.
         */
        fun of(file: ParcelFileDescriptor): FileStamp = try {
            val status = Os.fstat(file.fileDescriptor)
            val nanos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) status.st_mtim.tv_nsec else 0
            FileStamp(status.st_size, status.st_mtime, nanos)
        } catch (failed: ErrnoException) {
            throw InputReadException(IOException(failed))
        }
    }
}
