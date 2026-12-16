package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.RandomAccessRead
import com.tom_roush.pdfbox.pdfparser.PDFParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.Closeable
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
    private val scratch: WatchedScratch,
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

    /**
     * Relève le premier manque de place de la mémoire de travail depuis l'ouverture (D-059) : PdfBox peut l'avaler, et
     * ce qu'il a fait d'un tampon qui n'a pas tenu ne s'écrit pas.
     *
     * @throws DiskFullException un tampon a manqué de place sur le disque.
     * @throws TooLargeException un tampon a dépassé le plafond de la mémoire de travail (D-060, décision 4).
     */
    fun checkRoom() = scratch.checkRoom()

    /**
     * [step] sur ce document ; puis, quelle qu'en soit l'issue, [checkReads] et [checkRoom], dans cet ordre (D-059,
     * D-060 décision 4). PdfBox charge encore des objets à la demande, pendant la garde, les mesures ou l'enregistrement
     * : ce qu'il fait d'une lecture ou d'un tampon qui ont échoué ne vaut rien, ni pour un plan ni pour une sortie. Ce
     * que [step] a levé en conséquence s'efface devant eux. Sauf un tas épuisé, sous toute forme ([meansOutOfMemory]),
     * qui l'emporte, comme sur l'annulation (§3) : le client doit l'apprendre pour arrêter `:pdf`, et il dit alors ce
     * qui manque au document (D-060, F1 à F4 ; D-061, E5).
     */
    // TooGenericExceptionCaught : rien n'est avalé, ce que [step] lève repart tel quel ; seul compte qu'il dise un tas
    // épuisé, quelle qu'en soit la forme.
    @Suppress("TooGenericExceptionCaught")
    inline fun <T> checked(step: () -> T): T {
        var exhausted = false
        try {
            return step()
        } catch (error: Throwable) {
            exhausted = error.meansOutOfMemory()
            throw error
        } finally {
            if (!exhausted) {
                checkReads()
                checkRoom()
            }
        }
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
 * illisible, car sans eux aucune garde ne peut juger ce qu'un outil lui ferait. Un document dont PdfBox a perdu une
 * partie que PdfRenderer lirait l'est aussi (D-060, décision 1) : l'écrire la perdrait en silence. Une erreur du
 * descripteur n'est pas un refus (§7) : elle sort d'ici en [InputReadException].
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
     * @throws DiskFullException la mémoire de travail a manqué de place sur le disque : jamais un refus ni un document
     *   ouvert, même si PdfBox l'a avalé (D-059).
     * @throws TooLargeException la mémoire de travail a atteint son plafond, avant le disque : de même (D-060,
     *   décision 4).
     * @throws IOException le descripteur ne donne pas sa taille, ou le dossier de [memory] ne s'emploie pas.
     */
    fun open(channel: FileChannel, password: Password?, memory: PdfMemory, checkpoint: () -> Unit): Opening {
        val reads = ChannelReads()
        var scratch: WatchedScratch? = null
        var document: PDDocument? = null
        var opening: Opening? = null
        try {
            val source = ChannelRandomAccess(channel, reads, checkpoint)
            val streams = WatchedScratch(memory).also { scratch = it }
            val parser = FilterRecordingParser(source, password?.text.orEmpty(), streams, checkpoint)
            val result = when (val refusal = parse(parser, password)) {
                null -> {
                    val parsed = parser.pdDocument.also { document = it }
                    when (val facts = factsOf(parsed, password, ChannelBytes(channel, reads, checkpoint), checkpoint)) {
                        null -> Opening.Refused(Refusal.Unreadable)
                        else -> Opening.Opened(OpenedDocument(parsed, facts, source, reads, channel, streams))
                    }
                }
                else -> Opening.Refused(refusal)
            }
            checkpoint()
            reads.failure?.let { throw it }
            // Le disque n'est écrit que par la mémoire de travail : tout manque de place y est noté, qu'il ait fait
            // échouer l'analyse, qu'il l'ait fait mentir (un objet à `null`), ou rien.
            streams.checkRoom()
            opening = result
            return result
        } finally {
            if (opening !is Opening.Opened) closeTogether(document, channel, scratch)
        }
    }

    /** Analyse le fichier ; nul s'il s'ouvre, sinon le motif du refus, que [open] ne rend qu'après la place vérifiée. */
    private fun parse(parser: FilterRecordingParser, password: Password?): Refusal? =
        orIfMalformed(Refusal.Unreadable) {
            try {
                parser.parse()
                null
            } catch (expected: InvalidPasswordException) {
                if (password == null) Refusal.PasswordRequired else Refusal.WrongPassword
            } catch (failure: IOException) {
                refusalOf(parser.filter, parser.revision, passwordGiven = password != null, failure.cause)
            }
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
     * Les faits de [document], dont les octets sont [bytes] ; nul si une partie ne s'en lit pas. PdfBox charge encore
     * des objets à la demande, et en déborde : [open] ne rend ce refus qu'après la place vérifiée.
     */
    private fun factsOf(
        document: PDDocument,
        password: Password?,
        bytes: ByteSource,
        checkpoint: () -> Unit,
    ): DocumentFacts? =
        orIfMalformed(null) {
            try {
                DocumentFacts.read(document, password, bytes, checkpoint)
            } catch (expected: IOException) {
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
     * ce `checkpoint` à sa fin, qui la relève. Un tas épuisé sous la forme qu'Android lui donne dans `String.getBytes`
     * ([meansOutOfMemory]) n'est pas un fichier mal formé : il sort d'ici (D-061, E5).
     */
    // TooGenericExceptionCaught : le filet lui-même ; PdfBox ne dit pas quelles exceptions d'exécution il lève.
    @Suppress("TooGenericExceptionCaught")
    internal inline fun <T> orIfMalformed(malformed: T, read: () -> T): T = try {
        read()
    } catch (failure: RuntimeException) {
        if (failure.meansOutOfMemory()) throw failure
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
 *
 * Il fait aussi échouer l'analyse qui a perdu une partie du document que PdfRenderer lirait (D-060, décision 1) :
 * l'écrire la perdrait en silence. [checkpoint] à chaque objet et à chaque page parcourus.
 */
private class FilterRecordingParser(
    source: RandomAccessRead,
    password: String,
    scratch: WatchedScratch,
    private val checkpoint: () -> Unit,
) : PDFParser(source, password, scratch) {
    var filter: String? = null
        private set
    var revision: Int = 0
        private set

    /**
     * Appelé par `PDFParser.initialParse` une fois chargé tout ce que `/Root` et `/Info` atteignent (`parseDictObjects`)
     * et `/Encrypt` lu : le parcours voit le document tel que PdfBox l'a lu, avant que sa réparation n'y touche. Quand
     * PdfBox a reconstruit le trailer, `super` retire des `/Kids` les enfants nuls, les pages écrites en ligne et des
     * doublons, puis récrit `/Count` (bytecode de `checkPagesDictionary`) : la réécriture complète, seul mode d'un
     * fichier réparé, perdrait ces pages. Un enfant nul n'est pas une page de [PageTree] : le retirer ne perd rien.
     *
     * @throws IOException un objet que PdfBox n'a pas lu, et que PDFium lit ([UnreadObjects]), ou des pages que sa
     *   réparation a retirées : `PDFParser.parse` ferme alors son document, et l'ouverture le refuse, illisible.
     */
    override fun checkPages(root: COSDictionary?) {
        val trailer = document.trailer
        val loaded = listOf(COSName.ROOT, COSName.INFO, COSName.ENCRYPT).map(trailer::getItem)
        val unread = UnreadObjects.anyUnder(loaded, document.xrefTable, checkpoint)
        val before = root?.let { PageTree.of(it, checkpoint).slots.size }
        super.checkPages(root)
        val dropped = root != null && PageTree.of(root, checkpoint).slots.size != before
        if (unread || dropped) throw IOException("partie du document perdue (non lue : $unread, pages retirées : $dropped)")
    }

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
