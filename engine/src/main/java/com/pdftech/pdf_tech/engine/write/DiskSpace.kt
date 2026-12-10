package com.pdftech.pdf_tech.engine.write

import android.os.storage.StorageManager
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
     * @throws IOException la place manque.
     */
    fun free(directory: File, bytes: Long)

    /**
     * Réserve [bytes] octets au fichier ouvert [file], dont c'est désormais la taille ; Android vide au besoin les caches
     * des autres applis.
     *
     * @throws IOException la place manque, ou le fichier ne se réserve pas.
     */
    fun reserve(file: FileDescriptor, bytes: Long)
}

/** [DiskSpace] selon Android (API 26) : `StorageManager.getAllocatableBytes` et `allocateBytes`. */
internal class AndroidDiskSpace(private val storage: StorageManager) : DiskSpace {
    override fun allocatableBytes(directory: File): Long = storage.getAllocatableBytes(storage.getUuidForPath(directory))

    override fun free(directory: File, bytes: Long) = storage.allocateBytes(storage.getUuidForPath(directory), bytes)

    override fun reserve(file: FileDescriptor, bytes: Long) = storage.allocateBytes(file, bytes)
}
