package com.pdftech.pdf_tech.engine.write

import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import java.io.File
import java.io.FileDescriptor
import java.io.RandomAccessFile
import kotlin.math.abs

/**
 * Les tests qui prennent la place du disque ne tournent que sur un émulateur (R-20, D-057 partie B) : jamais sur un
 * téléphone, le S9 compris, dont le disque sert à autre chose.
 */
internal fun onEmulator(): Boolean = Build.HARDWARE in EMULATOR_HARDWARE

/**
 * Prend dans [file], par les écritures de l'appli elle-même, toute la place que le noyau lui donne encore, jusqu'à ce
 * qu'il refuse le plus petit bloc : `posix_fallocate`, qui n'écrit rien, donc vite. Ce refus est celui d'un disque plein
 * pour l'appli : `ENOSPC`, ou `EDQUOT` là où un quota par uid l'arrête avant (Android 8.0 : vers 90 % du disque, D-057).
 * Pour le processus `:probe`, d'où le shell n'est pas joignable ; un test qui veut le disque plein pour tous prend
 * [Ballast.fill]. Effacer [file] rend la place. Sur un téléphone, une erreur de programmation : rien n'est pris.
 */
internal fun fillDisk(file: File) {
    check(onEmulator()) { "le disque d'un téléphone ne se remplit pas" }
    RandomAccessFile(file, "rw").use { filler ->
        var length = filler.length()
        var chunk = LARGEST_CHUNK_BYTES
        while (chunk >= SMALLEST_CHUNK_BYTES) {
            if (allocated(filler.fd, length, chunk)) length += chunk else chunk /= 2
        }
    }
}

/** Vrai si le disque a donné [bytes] octets de plus à [file], à partir de [offset] ; faux s'il est plein pour l'appli. */
private fun allocated(file: FileDescriptor, offset: Long, bytes: Long): Boolean = try {
    Os.posix_fallocate(file, offset, bytes)
    true
} catch (refused: ErrnoException) {
    if (refused.errno != OsConstants.ENOSPC && refused.errno != OsConstants.EDQUOT) throw refused
    false
}

/**
 * Un lest (R-20) : de la place du disque prise surtout par un autre uid que l'appli, le shell, comme les photos et les
 * autres applis d'un vrai téléphone. Android 8.0 arrête chaque uid vers 90 % du disque, le shell compris, avant la
 * réserve de stockage bas (D-057) : ce que le shell ne peut plus prendre, l'appli le prend sur sa propre part, petite.
 * Ni l'un ni l'autre n'est un cache qu'Android effacerait. La part du shell vit dans `/data/local/tmp`, sur le disque
 * des espaces de travail ([WorkspaceRef.rootIn], dans `noBackupFilesDir`) sur un émulateur : [leave] le vérifie à son
 * effet. Le test le pose depuis son propre processus, où l'instrumentation joint le shell. Émulateurs seulement ;
 * [close] le retire.
 */
internal class Ballast(context: Context) : AutoCloseable {
    private val storage = context.getSystemService(StorageManager::class.java)
    private val disk = context.noBackupFilesDir
    private val uuid = storage.getUuidForPath(disk)
    private val ownPart = File(disk, "lest")
    private var parts = 0

    /**
     * La place libre que [fill] a laissée : moins de 4 Kio pour l'appli, ou davantage là où son quota l'arrête avant
     * (Android 8.0) ; nul tant que le disque n'est pas plein.
     */
    private var leftWhenFull: Long? = null

    init {
        check(onEmulator()) { "le disque d'un téléphone ne se leste pas" }
        // Un lest qu'un test arrêté en route aurait laissé.
        clear()
    }

    /**
     * Leste le disque pour qu'il ne reste à l'appli que [bytes] octets allouables, au sens d'Android
     * (`getAllocatableBytes` : place libre et caches des autres applis, moins la réserve de stockage bas) ; un lest
     * précédent est d'abord retiré, et les caches vidés ([emptyCaches]).
     */
    fun leave(bytes: Long) {
        clear()
        emptyCaches()
        val weight = allocatableBytes() - bytes
        check(weight > 0) { "le disque n'a déjà plus $bytes octets allouables" }
        take(weight)
        val rest = allocatableBytes() - bytes
        if (rest > 0) RandomAccessFile(ownPart, "rw").use { storage.allocateBytes(it.fd, rest) }
        val left = allocatableBytes()
        check(abs(left - bytes) <= SLACK_BYTES) { "le lest laisse $left octets allouables, pas $bytes" }
    }

    /**
     * Le disque plein pour tous : le shell prend toute la place libre qu'il peut, par blocs qui diminuent jusqu'à
     * 4 Kio, puis l'appli le reste ([fillDisk]).
     */
    fun fill() {
        var chunk = LARGEST_CHUNK_BYTES
        while (chunk >= SMALLEST_CHUNK_BYTES) {
            if (chunk > freeBytes() || !took(chunk)) chunk /= 2
        }
        fillDisk(ownPart)
        leftWhenFull = freeBytes()
    }

    /**
     * Garde plein le disque de [fill] : la place qu'Android rend depuis (un fichier effacé, la préallocation d'ext4
     * qu'un fichier fermé libère, des caches vidés), l'appli la reprend aussitôt ([fillDisk]). Un disque rempli à un
     * instant ne le reste pas, et une écriture qui suit peut passer : à appeler à chaque point de contrôle de ce qui doit
     * le rencontrer. Un `statvfs` seulement, si rien n'a été rendu.
     */
    fun keepFull() {
        val left = checkNotNull(leftWhenFull) { "le disque n'a pas été rempli" }
        if (freeBytes() > left) {
            fillDisk(ownPart)
            leftWhenFull = freeBytes()
        }
    }

    override fun close() {
        leftWhenFull = null
        ownPart.delete()
        shell("rm -rf $DIRECTORY")
    }

    private fun allocatableBytes(): Long = storage.getAllocatableBytes(uuid)

    /** La place libre du disque pour qui n'est pas root, comme `df` la montre. */
    private fun freeBytes(): Long = Os.statvfs(disk.path).let { it.f_bavail * it.f_frsize }

    /** Vrai si le disque a donné [bytes] octets au lest ; faux s'il les a refusés, dont il garde parfois une part. */
    private fun took(bytes: Long): Boolean {
        val before = freeBytes()
        take(bytes)
        return before - freeBytes() >= bytes
    }

    /** Un fichier de plus de [bytes] octets dans le lest, que le shell alloue sans l'écrire. */
    private fun take(bytes: Long) {
        shell("fallocate -l $bytes $DIRECTORY/${parts++}")
    }

    private fun clear() {
        close()
        shell("mkdir -p $DIRECTORY")
    }
}

/**
 * Vide les caches de toutes les applis. Android ne compte pas comme allouables ceux qui tiennent dans sa réserve, mais
 * son surveillant du stockage bas, qui passe chaque minute, les vide quand même : la place que le lest vient de prendre
 * reviendrait (14 Mio, vu sur l'API 34). Émulateurs seulement, comme le lest.
 */
internal fun emptyCaches() {
    check(onEmulator()) { "les caches d'un téléphone ne se vident pas" }
    shell("pm trim-caches $MORE_THAN_ANY_DISK")
}

/**
 * Lance [command] comme l'utilisateur shell et attend sa fin, que marque la fin de sa sortie. Pas d'interprète : les
 * mots sont séparés aux espaces, sans guillemets ni motifs ; une erreur ne se voit qu'à son effet.
 */
private fun shell(command: String) {
    val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
}

/** `Build.HARDWARE` des émulateurs d'Android : `ranchu` (QEMU 2 et suivants), `goldfish` (les plus anciens). */
private val EMULATOR_HARDWARE = setOf("ranchu", "goldfish")

/** Le dossier du lest, à l'utilisateur shell. */
private const val DIRECTORY = "/data/local/tmp/pdf-tech-lest"

/** Plus de place que tout disque n'en a. */
internal const val MORE_THAN_ANY_DISK = 1L shl 50

private const val LARGEST_CHUNK_BYTES = 1L shl 30
private const val SMALLEST_CHUNK_BYTES = 4L * 1024

/** L'écart admis entre ce que le lest laisse et ce qu'on lui demande : ses métadonnées, et la vie du système autour. */
private const val SLACK_BYTES = 1L shl 20
