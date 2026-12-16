package com.pdftech.pdf_tech.engine.write

import android.content.Context
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.Os
import com.pdftech.pdf_tech.engine.document.DiskFullException
import com.pdftech.pdf_tech.engine.document.causes
import java.io.File
import java.io.FileDescriptor
import java.io.IOException

/**
 * La place du disque des espaces de travail (R-20, D-057) : ce qu'une écriture peut encore y prendre, et la réserver.
 * C'est ce qu'Android permet à une appli : la place libre, plus les caches des autres applis, qu'il viderait, moins sa
 * réserve de stockage bas (5 à 10 % du disque selon la version, au plus 500 Mio par défaut). Un document qui ne
 * tiendrait qu'en l'entamant est refusé d'avance.
 */
internal interface DiskSpace {
    /**
     * Les octets qu'une écriture sous [directory] peut prendre, pour une écriture qui en veut [wanted] : le compte
     * d'Android, ou, s'ils y sont sûrement, une borne basse qui suffit à [wanted] ([QuickDiskSpace]).
     *
     * @throws IOException le disque de [directory] ne se lit pas.
     */
    fun allocatableBytes(directory: File, wanted: Long): Long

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

    companion object {
        /** La place de la production : celle d'Android, qui n'est demandée que si elle n'est pas sûrement là. */
        fun of(context: Context): DiskSpace =
            QuickDiskSpace(AndroidDiskSpace(context.getSystemService(StorageManager::class.java)), KernelVolume)
    }
}

/** [DiskSpace] selon Android (API 26) : `StorageManager.getAllocatableBytes` et `allocateBytes`. */
internal class AndroidDiskSpace(private val storage: StorageManager) : DiskSpace {
    /** Le compte d'Android, quoi qu'on veuille. */
    override fun allocatableBytes(directory: File, wanted: Long): Long =
        storage.getAllocatableBytes(storage.getUuidForPath(directory))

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

/**
 * [DiskSpace] qui ne demande à [android] que si la place n'est pas sûrement là (D-061, E3.5). Chaque compte d'Android
 * prend environ 0,1 s sur un téléphone (S9), et une étape en fait trois ; lire le disque au noyau ([volume]) prend
 * quelques microsecondes.
 *
 * La place est sûrement là si le disque a, de libre pour une appli, ce qui est voulu plus [MARGIN_BYTES] : la place
 * allouable vaut alors au moins le libre moins la marge, rien n'est à libérer, et une réservation s'alloue au fichier
 * par le noyau. Sinon, ou si le disque refuse l'allocation, Android en juge. Le chemin rapide ne prend donc jamais dans
 * ce que le système garde, et un disque qui se remplit retrouve le chemin d'Android, ses refus et leur sens (D-059).
 */
internal class QuickDiskSpace(private val android: DiskSpace, private val volume: Volume) : DiskSpace {
    override fun allocatableBytes(directory: File, wanted: Long): Long =
        surely(volume.usableBytes(directory)).takeIf { it >= wanted } ?: android.allocatableBytes(directory, wanted)

    override fun free(directory: File, bytes: Long) {
        if (surely(volume.usableBytes(directory)) < bytes) android.free(directory, bytes)
    }

    override fun reserve(file: FileDescriptor, bytes: Long) {
        if (surely(volume.usableBytes(file)) < bytes || !volume.allocated(file, bytes)) android.reserve(file, bytes)
    }

    companion object {
        /**
         * La marge sur la réserve de stockage bas d'Android : deux fois son plus haut défaut, 500 Mio
         * (`StorageManager.getStorageLowBytes`). La place allouable d'Android vaut le libre, plus les caches qu'il peut
         * vider, moins cette réserve : le libre moins la marge n'est jamais au-dessus. Un téléphone réglé au-delà
         * (`sys_storage_threshold_max_bytes`) verrait au pire l'alerte de stockage bas : rien ne s'y perd.
         */
        const val MARGIN_BYTES = 1L shl 30

        /** Ce que [usableBytes] octets libres pour une appli lui laissent sûrement prendre. */
        private fun surely(usableBytes: Long) = usableBytes - MARGIN_BYTES
    }
}

/** Le disque vu du noyau, sans Android : ce qu'il a de libre pour une appli (`f_bavail`), et l'allocation d'un fichier. */
internal interface Volume {
    /** Les octets libres pour une appli sur le disque de [directory] ; zéro s'il ne se lit pas. */
    fun usableBytes(directory: File): Long

    /** Les octets libres pour une appli sur le disque du fichier ouvert [file] ; zéro s'il ne se lit pas. */
    fun usableBytes(file: FileDescriptor): Long

    /** Vrai si [file] a désormais [bytes] octets alloués, et cette taille au moins ; faux si le disque les refuse. */
    fun allocated(file: FileDescriptor, bytes: Long): Boolean
}

/** [Volume] selon le noyau : `statvfs`, `fstatvfs`, `posix_fallocate`. */
internal object KernelVolume : Volume {
    override fun usableBytes(directory: File): Long = directory.usableSpace

    override fun usableBytes(file: FileDescriptor): Long = try {
        Os.fstatvfs(file).run { f_bavail * f_frsize }
    } catch (expected: ErrnoException) {
        0
    }

    /** Un refus, quel qu'il soit : Android en jugera, et ses erreurs disent ce qu'elles sont ([AndroidDiskSpace.reserve]). */
    override fun allocated(file: FileDescriptor, bytes: Long): Boolean = try {
        Os.posix_fallocate(file, 0, bytes)
        true
    } catch (expected: ErrnoException) {
        false
    }
}
