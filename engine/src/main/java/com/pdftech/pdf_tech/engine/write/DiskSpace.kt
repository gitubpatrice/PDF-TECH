package com.pdftech.pdf_tech.engine.write

import android.os.storage.StorageManager
import android.system.ErrnoException
import com.pdftech.pdf_tech.engine.document.DiskFullException
import com.pdftech.pdf_tech.engine.document.causes
import java.io.File
import java.io.FileDescriptor
import java.io.IOException

/**
 * La place du disque des espaces de travail (R-20, D-057) : ce qu'une écriture peut encore y prendre, et la réserver.
 * C'est ce qu'Android permet à une appli : la place libre, plus les caches des autres applis, qu'il viderait, moins sa
 * réserve de stockage bas (par défaut 10 % du disque, au plus 500 Mio). Un document qui ne tiendrait qu'en l'entamant
 * est refusé d'avance.
 */
internal interface DiskSpace {
    /**
     * Les octets qu'une écriture sous [directory] peut prendre.
     *
     * @throws IOException le disque de [directory] ne se lit pas.
     */
    fun allocatableBytes(directory: File): Long

    /**
     * Rend libres [bytes] octets sur le disque de [directory], pour une écriture qui suit : Android vide au besoin les
     * caches des autres applis, sans rien réserver.
     *
     * @throws DiskFullException la place manque : Android n'a pas pu la libérer, même s'il l'annonçait (D-059).
     * @throws IOException le disque ne se lit pas.
     */
    fun free(directory: File, bytes: Long)

    /**
     * Réserve [bytes] octets au fichier ouvert [file], dont c'est désormais la taille ; Android vide au besoin les caches
     * des autres applis.
     *
     * @throws DiskFullException la place manque : Android n'a pas pu la libérer, ou le disque l'a refusée (D-059).
     * @throws IOException le fichier ne se réserve pas.
     */
    fun reserve(file: FileDescriptor, bytes: Long)
}

/** [DiskSpace] selon Android (API 26) : `StorageManager.getAllocatableBytes` et `allocateBytes`. */
internal class AndroidDiskSpace(private val storage: StorageManager) : DiskSpace {
    override fun allocatableBytes(directory: File): Long = storage.getAllocatableBytes(storage.getUuidForPath(directory))

    /** `allocateBytes` sur le volume ne lève que faute d'avoir libéré la place (AOSP, `StorageManagerService`). */
    override fun free(directory: File, bytes: Long) {
        val volume = storage.getUuidForPath(directory)
        try {
            storage.allocateBytes(volume, bytes)
        } catch (refused: IOException) {
            throw DiskFullException(refused)
        }
    }

    /**
     * `allocateBytes` sur le descripteur (AOSP, `StorageManager`) libère d'abord la place sur le volume, ce qui ne lève
     * que faute de l'avoir libérée, puis l'alloue au fichier (`posix_fallocate`), trois fois si le disque la refuse
     * (`ENOSPC`). Ces deux refus-là sont des `IOException` sans `ErrnoException` : un disque plein, comme pour [free].
     * Toute autre erreur du fichier porte son `ErrnoException`, et sort telle quelle.
     */
    override fun reserve(file: FileDescriptor, bytes: Long) {
        try {
            storage.allocateBytes(file, bytes)
        } catch (failure: IOException) {
            throw if (failure.causes().none { it is ErrnoException }) DiskFullException(failure) else failure
        }
    }
}
