package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.tom_roush.pdfbox.io.RandomAccessRead
import com.tom_roush.pdfbox.io.ScratchFile
import com.tom_roush.pdfbox.pdfparser.PDFParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel

/** Ce que donne l'ouverture d'un PDF (R-14). */
internal sealed interface Opening {
    /** Ouvert, avec ses faits ; l'appelant le ferme. */
    class Opened(val document: OpenedDocument) : Opening

    /** Il ne s'ouvre pas : le motif, que l'outil rend tel quel (R-11). */
    data class Refused(val reason: Refusal) : Opening
}

/** Un document ouvert, ses faits, son descripteur et la mémoire de travail de ses flux : fermés ensemble. */
internal class OpenedDocument(
    val document: PDDocument,
    val facts: DocumentFacts,
    /**
     * Les octets d'où [document] a été analysé, ceux que les faits ont jugés : ce que l'ajout incrémental recopie en
     * tête de sa sortie (D-057). Ils restent au document, qui les ferme.
     */
    val source: RandomAccessRead,
    private val reads: ChannelReads,
    private val channel: FileChannel,
    private val scratch: ScratchFile,
) : AutoCloseable {
    /**
     * Relève la première erreur du descripteur depuis l'ouverture : PdfBox lit encore [source] après elle (objets
     * chargés à la demande, préfixe d'un ajout), et peut rattraper l'erreur pour réparer ce qu'il lit. Ce qu'il en a
     * fait ne s'écrit pas.
     *
     * @throws InputReadException une lecture a échoué.
     */
    fun checkReads() {
        reads.failure?.let { throw it }
    }

    override fun close() = closeTogether(document, channel, scratch)
}

/**
 * La seule ouverture d'un PDF dans le moteur (R-14) : le seul code qui analyse un fichier en `PDDocument`, avec le
 * réglage de mémoire, et qui en lit aussitôt les faits (R-15).
 *
 * Sans mot de passe, le mot de passe vide est essayé : un document protégé par son seul propriétaire s'ouvre. Le
 * chiffrement par certificat (`/Adobe.PubSec`) est refusé par PdfBox lui-même, avant BouncyCastle (D-055) : sa garde
 * est celle de Read Files Tech (`data/viewer/pdf/PdfUnlock.kt`, commit 3f474a8, D-016), lue dans le bytecode de
 * PdfBox-Android 2.0.27.0 — le gestionnaire de clé publique lève une `IOException` à ses premières instructions sur
 * une ouverture par mot de passe, sans toucher à BouncyCastle ni aux fournisseurs de cryptographie.
 *
 * Tout fichier donne un document ou un refus (R-11) : un document dont les faits ne se lisent pas est refusé comme
 * illisible, car sans eux aucune garde ne peut juger ce qu'un outil lui ferait. Une erreur du descripteur n'est pas un
 * refus (§7) : elle sort d'ici en [InputReadException].
 */
internal object DocumentOpener {
    private const val STANDARD = "Standard"
    private const val PUBLIC_KEY = "Adobe.PubSec"

    /** Les révisions du gestionnaire standard qui passent le mot de passe par SASLprep (ISO 32000-2 §7.6.4.3.3). */
    private const val SASLPREP_REVISION = 5

    /**
     * Ouvre le PDF de [channel], qui appartient dès lors à l'ouverture : il est fermé ici sur tout chemin, sauf celui
     * du document ouvert, qui le fermera. [checkpoint] est appelé à chaque page lue, pour que l'ouverture d'un gros
     * fichier s'annule (§3), et une fois encore à la fin : il doit lever tant que la tâche est annulée
     * ([com.pdftech.pdf_tech.engine.job.JobScope.checkpoint]), car PdfBox ou le filet de [orIfMalformed] ont pu
     * avaler sa première exception. Ce qu'il lève sort d'ici, tout étant fermé.
     *
     * @throws InputReadException le descripteur ne s'est pas lu, quoi que PdfBox en ait fait.
     * @throws IOException le descripteur ne donne pas sa taille, le dossier de [memory] ne s'emploie pas, ou le disque
     *   s'est rempli pendant l'analyse : jamais un refus ([rethrowIfDiskFull]).
     */
    fun open(channel: FileChannel, password: Password?, memory: PdfMemory, checkpoint: () -> Unit): Opening {
        val reads = ChannelReads()
        var scratch: ScratchFile? = null
        var document: PDDocument? = null
        var opening: Opening? = null
        try {
            val source = ChannelRandomAccess(channel, reads, checkpoint)
            val streams = ScratchFile(memory.setting).also { scratch = it }
            val parser = FilterRecordingParser(source, password?.text.orEmpty(), streams)
            val diskFull = { failure: IOException -> rethrowIfDiskFull(failure, memory.scratchDir, reads) }
            val result = when (val refusal = parse(parser, password, diskFull)) {
                null -> {
                    val parsed = parser.pdDocument.also { document = it }
                    when (val facts = factsOf(parsed, password, ChannelBytes(channel, reads, checkpoint), diskFull)) {
                        null -> Opening.Refused(Refusal.Unreadable)
                        else -> Opening.Opened(OpenedDocument(parsed, facts, source, reads, channel, streams))
                    }
                }
                else -> Opening.Refused(refusal)
            }
            checkpoint()
            reads.failure?.let { throw it }
            opening = result
            return result
        } finally {
            if (opening !is Opening.Opened) closeTogether(document, channel, scratch)
        }
    }

    /** Analyse le fichier ; nul s'il s'ouvre, sinon le motif du refus. [diskFull] lève sur un disque plein. */
    private fun parse(parser: FilterRecordingParser, password: Password?, diskFull: (IOException) -> Unit): Refusal? =
        orIfMalformed(Refusal.Unreadable) {
            try {
                parser.parse()
                null
            } catch (expected: InvalidPasswordException) {
                if (password == null) Refusal.PasswordRequired else Refusal.WrongPassword
            } catch (failure: IOException) {
                diskFull(failure)
                refusalOf(parser.filter, parser.revision, passwordGiven = password != null, failure.cause)
            }
        }

    /**
     * Un disque plein n'est jamais un fichier illisible (D-057, §7) : l'erreur d'analyse [failure] sort telle quelle si
     * elle le dit ([meansDiskFull]), et en [DiskFullException] si le disque de [scratchDir], où PdfBox déborde, n'a
     * presque plus de place ([diskNearlyFull]). Mesuré ici, avant que la fermeture n'efface le débordement ; et pas
     * quand le descripteur a échoué ([reads]) : c'est alors l'entrée qui ne se lit pas.
     */
    private fun rethrowIfDiskFull(failure: IOException, scratchDir: File, reads: ChannelReads) {
        if (failure.meansDiskFull()) throw failure
        if (reads.failure == null && diskNearlyFull(scratchDir)) throw DiskFullException(failure)
    }

    /**
     * Le motif d'une analyse qui a levé une `IOException` de cause [cause] : le gestionnaire de chiffrement que demande
     * le fichier, [filter] (nul s'il n'en demande pas, ou s'il ne se lit pas), de révision [revision], le dit.
     *
     * Révision 5 et au-delà, PdfBox passe le mot de passe donné par SASLprep, qui refuse certains caractères (de
     * contrôle, par exemple) par une `IllegalArgumentException`, enveloppée dans l'`IOException` de l'ouverture
     * (bytecode de PdfBox-Android 2.0.27.0, `COSParser.prepareDecryption`). Un producteur conforme applique SASLprep à
     * ses mots de passe : celui-là n'est donc pas celui du fichier. Un fichier mal formé dont la clé lèverait la même
     * exception donnerait le même motif : un mot de passe redemandé, jamais un document ouvert. Avant la révision 5,
     * PdfBox n'applique pas SASLprep : la même cause y est un fichier illisible.
     */
    internal fun refusalOf(filter: String?, revision: Int, passwordGiven: Boolean, cause: Throwable?): Refusal =
        when (filter) {
            null -> Refusal.Unreadable
            STANDARD -> {
                val refusedBySaslPrep = passwordGiven && revision >= SASLPREP_REVISION &&
                    cause is IllegalArgumentException
                if (refusedBySaslPrep) Refusal.WrongPassword else Refusal.Unreadable
            }
            PUBLIC_KEY -> Refusal.CertificateEncryption
            else -> Refusal.UnknownEncryption
        }

    /**
     * Les faits de [document], dont les octets sont [bytes] ; nul si une partie ne s'en lit pas. [diskFull] lève sur un
     * disque plein : PdfBox charge encore des objets à la demande, et en déborde.
     */
    private fun factsOf(
        document: PDDocument,
        password: Password?,
        bytes: ByteSource,
        diskFull: (IOException) -> Unit,
    ): DocumentFacts? = orIfMalformed(null) {
        try {
            DocumentFacts.read(document, password, bytes)
        } catch (failure: IOException) {
            diskFull(failure)
            null
        }
    }

    /**
     * [read], ou [malformed] si PdfBox s'est arrêté sur un fichier mal formé sans le dire par une `IOException`.
     * Mesurés sur le corpus `limites/` (API 34) : `ClassCastException` (des `/Kids` qui ne sont pas un tableau),
     * `IndexOutOfBoundsException` (un `/ID` vide), et `StackOverflowError` (un champ qui est son propre parent, des
     * tableaux emboîtés par dizaines de milliers). Une entrée de la liste fermée de R-22.
     *
     * L'exception du `checkpoint` de [open], qui n'hérite pas d'`IOException`, est avalée ici aussi : [open] rappelle
     * ce `checkpoint` à sa fin, qui la relève.
     */
    // TooGenericExceptionCaught : le filet lui-même ; PdfBox ne dit pas quelles exceptions d'exécution il lève.
    @Suppress("TooGenericExceptionCaught")
    private inline fun <T> orIfMalformed(malformed: T, read: () -> T): T = try {
        read()
    } catch (expected: RuntimeException) {
        malformed
    } catch (expected: StackOverflowError) {
        malformed
    }
}

/**
 * Ferme [resources] dans l'ordre, chacune même si une précédente a échoué, sans lever : ce sont des ressources de
 * lecture, dont la fermeture n'a rien à rendre, et son erreur masquerait celle qui fait fermer. Fermer deux fois ne
 * fait rien : PdfBox ferme déjà sa source et sa mémoire avec son document.
 */
internal fun closeTogether(vararg resources: Closeable?) {
    for (resource in resources) {
        try {
            resource?.close()
        } catch (ignored: IOException) {
            // Rien à rendre : voir plus haut.
        }
    }
}

/**
 * Le parseur de PdfBox, qui garde le gestionnaire de chiffrement que demande le fichier (son nom et sa révision) quand
 * l'ouverture échoue : `PDFParser.parse` ferme et oublie son document sur toute exception, et avec lui le dictionnaire
 * de chiffrement que lit `getEncryption`, lu ici avant, dans la même analyse. Read Files Tech, même fichier (D-016).
 */
private class FilterRecordingParser(source: RandomAccessRead, password: String, scratch: ScratchFile) :
    PDFParser(source, password, scratch) {
    var filter: String? = null
        private set
    var revision: Int = 0
        private set

    override fun initialParse() {
        try {
            super.initialParse()
        } catch (e: IOException) {
            val recorded = try {
                encryption
            } catch (expected: IOException) {
                null
            }
            filter = recorded?.filter
            revision = recorded?.revision ?: 0
            throw e
        }
    }
}
