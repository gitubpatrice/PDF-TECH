package com.pdftech.pdf_tech.engine.job

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import com.pdftech.pdf_tech.engine.contract.InputFingerprint
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.Admission
import com.pdftech.pdf_tech.engine.document.ByteSource
import com.pdftech.pdf_tech.engine.document.InputReadException
import com.pdftech.pdf_tech.engine.document.Limit
import com.pdftech.pdf_tech.engine.document.ToolLimits
import com.pdftech.pdf_tech.engine.write.Workspace
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

/**
 * La copie de l'entrée d'une étape, et son empreinte : [channel] est LE descripteur de la copie pour toute l'étape
 * (D-057). Il a servi à l'empreinte ; il sert ensuite à l'ouverture du document et au préfixe de l'ajout incrémental.
 * Rien ne rouvre la copie par son chemin entre les trois.
 *
 * L'étape la ferme à sa fin, quel qu'en soit le chemin : l'ouverture, qui la ferme avec le document, peut ne jamais
 * venir (un plafond d'avant PdfBox, une annulation pendant leur lecture, D-061). Fermée deux fois, elle ne l'est
 * qu'une.
 */
internal class CopiedInput(val fingerprint: InputFingerprint, val channel: FileChannel) : Closeable {
    override fun close() = channel.close()
}

/** Ce que donne la copie de l'entrée : la copie, la place qui manque pour la faire, ou un plafond qui la refuse. */
internal sealed interface Copying {
    class Copied(val input: CopiedInput) : Copying

    /** Il manque [missingBytes] octets pour la copie (R-20) : rien n'a été lu, rien n'est écrit. */
    data class NoRoom(val missingBytes: Long) : Copying

    /** Les plafonds de l'outil refusent l'entrée, tous à la fois (R-13, D-060) ; rien n'est gardé. */
    data class TooLarge(val reasons: List<Refusal.TooLarge>) : Copying {
        init {
            require(reasons.isNotEmpty()) { "un refus sans motif" }
        }
    }
}

/**
 * La copie de l'entrée d'une demande sur un document, dans `input/` de son espace de travail (D-057,
 * docs/03-ARCHITECTURE.md §6). `check` la fait ([copy]), et n'ouvre, ne juge et n'écrit qu'à partir d'elle ; `run` la
 * rouvre si elle a encore l'empreinte du plan ([reopen]), sinon il recopie l'entrée.
 *
 * La copie est une boucle écrite à la main, sans `FileChannel.transferTo` ni `Files.copy`, la lecture et l'écriture
 * séparées :
 * - une lecture qui échoue est une entrée qui ne se lit pas ([InputReadException], que la tâche rend
 *   `InputUnavailable(READ_FAILED)`) ;
 * - une écriture qui échoue lève l'`IOException` de `RandomAccessFile`, qui porte l'`ErrnoException` du disque plein
 *   (`IoBridge`).
 *
 * Les plafonds de l'outil passent avant la place (R-13, D-060, décision 3) : libérer de la place n'y changerait rien.
 *
 * Un fichier ordinaire se lit par `pread` depuis l'octet 0, jamais à la position du descripteur, qu'un double
 * partage. Plus grand que son plafond, il est refusé sans rien lire ([Copying.TooLarge]). Sa place se réserve ensuite
 * ([DiskSpace][com.pdftech.pdf_tech.engine.write.DiskSpace]) : s'il ne tient pas, rien ne s'écrit, et la tâche le
 * refuse ([Copying.NoRoom]), sauf si les plafonds de sa structure, lus sur l'entrée même, le refusent déjà : plus de
 * place ne le sauverait pas. Une copie qui n'a pas la taille du fichier (changé pendant la lecture) est une entrée qui
 * ne se lit pas ; elle s'arrête dès qu'elle la dépasse.
 * Un tube ou une socket (un fournisseur qui n'a pas de fichier à donner) se lit en séquence, par `poll` à délai
 * court : un `read` bloqué n'atteindrait aucun `checkpoint`, et l'annulation finirait par arrêter `:pdf`. À la fin, le
 * fournisseur dit s'il a échoué (`checkError`) : sans cela, la copie serait tronquée, et PdfBox la réparerait sans
 * avis. Un tube simple ne le dit pas : ce cas-là reste au mieux. Sa taille n'étant pas connue, sa place ne se réserve
 * pas : un disque qui se remplit pendant sa copie est l'échec `StorageFull` (l'`errno` de l'écriture, §7). Sa copie
 * s'arrête dès qu'elle dépasse le plafond de taille, et il est refusé.
 *
 * Un descripteur mandataire (`StorageManager.openProxyFileDescriptor`, API 26 : un fournisseur en ligne qui télécharge
 * pendant qu'on lit) se présente comme un fichier ordinaire, et rien ne l'en distingue : son `pread` attend le
 * fournisseur sans atteindre de `checkpoint`. Une annulation pendant cette attente revient au chien de garde, qui
 * arrête `:pdf` (§3). Ce n'est pas un recul : PdfBox lisait déjà ce descripteur ainsi.
 *
 * La copie s'écrit en `.document.part`, et n'est nommée qu'une fois finie : une copie interrompue n'a jamais le nom
 * de la copie.
 */
internal object InputCopy {
    /** Le nom de la copie dans `input/`. */
    const val NAME = "document"

    /** Le nom de la copie en cours d'écriture dans `input/`. */
    const val PART_NAME = ".$NAME${Workspace.PART}"

    /**
     * Copie [source] dans `input/` de [workspace], en remplaçant une copie antérieure, et en calcule l'empreinte ; ou
     * dit ce que les plafonds de [limits] en refusent, ou la place qui manque pour la faire. [source] reste à
     * l'appelant. [checkpoint] est appelé à chaque morceau, et pendant l'attente d'un tube ; [meter] reçoit les octets
     * copiés d'un fichier ordinaire sur sa taille (D-060, décision 8), rien d'un tube, dont la taille n'est pas dite.
     *
     * @throws InputReadException [source] ne s'est pas lu en entier.
     * @throws IOException la copie ne s'écrit pas.
     */
    fun copy(
        source: ParcelFileDescriptor,
        workspace: Workspace,
        limits: ToolLimits,
        meter: Meter,
        checkpoint: () -> Unit,
    ): Copying {
        val directory = workspace.inputDirectory()
        val copy = File(directory, NAME)
        val part = File(directory, PART_NAME)
        // La copie d'un plan plus ancien n'est plus celle de l'espace : sa place sert à la nouvelle.
        copy.delete()
        val file = RandomAccessFile(part, "rw")
        var named: Copying.Copied? = null
        try {
            file.setLength(0)
            val transfer = Transfer(source, file, meter, checkpoint)
            val copying = transfer.refused(workspace, limits) ?: transfer.copied(limits.inputBytes)
            if (copying is Copying.Copied) {
                if (!part.renameTo(copy)) throw IOException("copie de l'entrée impossible à nommer")
                named = copying
            }
            return copying
        } finally {
            if (named == null) {
                file.close()
                part.delete()
            }
        }
    }

    /**
     * La copie de `input/` de [workspace], si elle a l'empreinte [expected] ; nul si elle manque (l'appli a recréé
     * l'espace, ou une mort de `:pdf` a interrompu la copie), ne se lit pas, ou en a une autre (un `check` plus récent
     * l'a remplacée). L'appelant recopie alors l'entrée. [meter] reçoit les octets relus sur la taille de la copie.
     */
    fun reopen(workspace: Workspace, expected: InputFingerprint, meter: Meter, checkpoint: () -> Unit): CopiedInput? {
        val file = openRegular(File(workspace.inputDirectory(), NAME)) ?: return null
        var reopened: CopiedInput? = null
        try {
            reopened = fingerprintOf(file, meter, checkpoint)
                ?.takeIf { it == expected }
                ?.let { CopiedInput(it, file.channel) }
            return reopened
        } finally {
            if (reopened == null) file.close()
        }
    }

    /**
     * Vrai si [source] est un fichier ordinaire ; faux pour un tube ou une socket, qui ne se lisent qu'en séquence.
     *
     * @throws InputReadException [source] ne se lit pas.
     */
    fun isRegularFile(source: ParcelFileDescriptor): Boolean = try {
        OsConstants.S_ISREG(Os.fstat(source.fileDescriptor).st_mode)
    } catch (failed: ErrnoException) {
        throw InputReadException(IOException(failed))
    }

    /**
     * La copie de `input/` de [workspace], ouverte en lecture seule : celle d'une session de la visionneuse, que
     * PdfRenderer lit (D-062, B5.1). Une session ne prend pas d'empreinte, et l'espace n'est qu'à l'appli : elle la
     * rouvre par son chemin, ce qu'une étape ne fait jamais (D-057).
     *
     * @throws IOException la copie ne s'ouvre pas.
     */
    fun openForReading(workspace: Workspace): ParcelFileDescriptor =
        ParcelFileDescriptor.open(File(workspace.inputDirectory(), NAME), ParcelFileDescriptor.MODE_READ_ONLY)

    /** [copy] ouvert en lecture s'il est un fichier ordinaire, pas un lien ; nul sinon, ou s'il vient de disparaître. */
    private fun openRegular(copy: File): RandomAccessFile? {
        if (!Files.isRegularFile(copy.toPath(), LinkOption.NOFOLLOW_LINKS)) return null
        return try {
            RandomAccessFile(copy, "r")
        } catch (expected: FileNotFoundException) {
            null
        }
    }

    /** L'empreinte de [file], lu depuis son début ; nul s'il ne se lit pas. */
    private fun fingerprintOf(file: RandomAccessFile, meter: Meter, checkpoint: () -> Unit): InputFingerprint? {
        val digest = MessageDigest.getInstance(SHA_256)
        val buffer = ByteArray(CHUNK_BYTES)
        var size = 0L
        try {
            val length = file.length()
            while (true) {
                checkpoint()
                val read = file.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
                size += read
                meter.advance(size, length)
            }
        } catch (expected: IOException) {
            return null
        }
        return InputFingerprint(size, digest.digest().toHexString())
    }

    /** Une copie de [source] dans [target], et son empreinte. */
    private class Transfer(
        private val source: ParcelFileDescriptor,
        private val target: RandomAccessFile,
        private val meter: Meter,
        private val checkpoint: () -> Unit,
    ) {
        private val descriptor: FileDescriptor = source.fileDescriptor
        private val status = reading { Os.fstat(descriptor) }
        private val regular = OsConstants.S_ISREG(status.st_mode)
        private val digest = MessageDigest.getInstance(SHA_256)
        private val buffer = ByteArray(CHUNK_BYTES)
        private var size = 0L

        /** L'attente de [readWhenReady] : des octets à lire, ou la fin du tube. */
        private val readable = arrayOf(
            StructPollfd().apply {
                fd = descriptor
                events = OsConstants.POLLIN.toShort()
            },
        )

        /**
         * Ce qui refuse l'entrée avant sa copie, dans cet ordre : un fichier plus grand que son plafond, seul ; s'il ne
         * tient pas sur le disque de [workspace], ce que sa structure fait refuser, ou à défaut la place qui manque.
         * Nul s'il passe : sa place est alors réservée.
         */
        fun refused(workspace: Workspace, limits: ToolLimits): Copying? {
            sizeRefusal(limits.inputBytes)?.let { return Copying.TooLarge(listOf(it)) }
            val missing = reserve(workspace)
            // Plus de place ne sauverait pas ce que sa structure fait refuser : il l'est sans en faire libérer.
            val refusals = if (missing > 0) structureRefusals(limits) else emptyList()
            return when {
                refusals.isNotEmpty() -> Copying.TooLarge(refusals)
                missing > 0 -> Copying.NoRoom(missing)
                else -> null
            }
        }

        /** La copie, et son empreinte ; un tube plus long que [limit] la fait refuser, et elle s'arrête là. */
        fun copied(limit: Limit): Copying =
            copy(limit)?.let { Copying.Copied(CopiedInput(it, target.channel)) } ?: Copying.TooLarge(listOf(limit.exceeded))

        /**
         * Réserve dans [workspace] la place d'un fichier ordinaire, sa taille étant connue : rend les octets qui
         * manquent, zéro s'il tient. Un tube ne se réserve pas, ni un fichier vide (rien à réserver, et `fallocate`
         * refuse une longueur nulle).
         */
        private fun reserve(workspace: Workspace): Long =
            if (regular && status.st_size > 0) workspace.reserve(target.fd, status.st_size) else 0

        /** Le refus d'un fichier ordinaire plus grand que [limit] ; nul pour un tube, dont la taille n'est pas dite. */
        private fun sizeRefusal(limit: Limit): Refusal.TooLarge? = if (regular) limit.refusal(status.st_size) else null

        /**
         * Ce que la structure d'un fichier ordinaire fait refuser ([ToolLimits.admission]), lue sur l'entrée même ;
         * rien pour un tube, qui ne se relit pas.
         */
        private fun structureRefusals(limits: ToolLimits): List<Refusal.TooLarge> {
            val admission = if (regular) limits.admission(DescriptorBytes(), checkpoint) else null
            return (admission as? Admission.Refused)?.reasons.orEmpty()
        }

        /** L'empreinte de la copie ; nul si un tube dépasse [limit] : sa copie s'arrête là. */
        private fun copy(limit: Limit): InputFingerprint? {
            if (regular) {
                val whole = copyAll(status.st_size) { reading { Os.pread(descriptor, buffer, 0, buffer.size, size) } }
                if (!whole || size != status.st_size) throw InputReadException(IOException("taille changée pendant la copie"))
            } else {
                if (!copyAll(limit.ceiling, ::readWhenReady)) return null
                reading { source.checkError() }
            }
            return InputFingerprint(size, digest.digest().toHexString())
        }

        /**
         * Copie ce que rend [read] jusqu'à la fin du fichier (zéro octet lu) ; faux dès que la copie dépasserait [limit]
         * octets, et elle s'arrête là.
         */
        private inline fun copyAll(limit: Long, read: () -> Int): Boolean {
            while (true) {
                checkpoint()
                val count = read()
                if (count == 0) return true
                size += count
                if (size > limit) return false
                digest.update(buffer, 0, count)
                target.write(buffer, 0, count)
                if (regular) meter.advance(size, status.st_size)
            }
        }

        /**
         * Les octets d'un fichier ordinaire, lus par `pread`, sans toucher la position du descripteur ; [checkpoint]
         * avant chaque lecture. Un fichier qui a raccourci depuis `fstat` ne se lit pas ([InputReadException]).
         */
        private inner class DescriptorBytes : ByteSource {
            override val length: Long = status.st_size

            override fun read(offset: Long, size: Int): ByteArray {
                checkpoint()
                val bytes = ByteArray(size)
                var read = 0
                while (read < size) {
                    val count = reading { Os.pread(descriptor, bytes, read, size - read, offset + read) }
                    if (count == 0) throw InputReadException(EOFException("fichier raccourci depuis sa taille"))
                    read += count
                }
                return bytes
            }
        }

        /** Attend que le tube ait des octets ou soit fini, en lisant l'annulation, puis lit. */
        private fun readWhenReady(): Int {
            while (reading { Os.poll(readable, POLL_MILLIS) } == 0) checkpoint()
            return reading { Os.read(descriptor, buffer, 0, buffer.size) }
        }

        /** [read], une lecture de [source] : son erreur est une entrée qui ne se lit pas. */
        private inline fun <T> reading(read: () -> T): T = try {
            read()
        } catch (failed: ErrnoException) {
            throw InputReadException(IOException(failed))
        } catch (failed: IOException) {
            throw InputReadException(failed)
        }
    }

    private const val SHA_256 = "SHA-256"
    private const val CHUNK_BYTES = 64 * 1024

    /** L'attente d'un tube entre deux `checkpoint` : court devant le délai de grâce de l'annulation (R-10). */
    private const val POLL_MILLIS = 100
}
