package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Passwords
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.io.RandomAccessRead
import com.tom_roush.pdfbox.pdfparser.PDFParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.PDEncryption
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

/**
 * Ce que dit la sonde de chiffrement d'un fichier qui en nomme un ([DocumentOpener.probe] ; D-062, B.5, point 2) : quel
 * mot de passe l'ouvre, ou pourquoi aucun.
 */
internal sealed interface EncryptionProbe {
    /** Le mot de passe utilisateur vide l'ouvre : un chiffré « propriétaire seul », que PdfRenderer ouvre aussi. */
    data object OpensWithoutPassword : EncryptionProbe

    /** Il en faut un, et celui de la demande l'ouvre : celui de l'utilisateur, ou celui du propriétaire. */
    data object OpensWithPassword : EncryptionProbe

    /** Aucun mot de passe de la demande ne l'ouvre : [reason] dit pourquoi. */
    data class Refused(val reason: Refusal) : EncryptionProbe

    /** PdfBox ne le lit pas : la sonde ne conclut rien. */
    data object Unread : EncryptionProbe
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
     * Relève la première erreur du descripteur depuis l'ouverture : PdfBox lit encore [source] après elle (le préfixe
     * d'un ajout), et peut rattraper l'erreur pour réparer ce qu'il lit. Ce qu'il en a fait ne s'écrit pas.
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
     * D-060 décision 4). PdfBox décode encore des flux à la demande, pendant la garde, les mesures ou l'enregistrement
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

    /**
     * [step] lit ce document sans rien y créer qui dure, une page par exemple (D-062, D.2.1) : [checked], et la mémoire de
     * travail qu'elle a prise se rend à sa fin ([WatchedScratch.operation]).
     *
     * @throws TooLargeException elle a demandé plus que son plafond ; la suivante repart de zéro.
     */
    fun <T> reading(step: () -> T): T = scratch.operation { checked(step) }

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
 *
 * Elle a une sonde ([probe]) : la même analyse, arrêtée une fois le déchiffrement préparé, qui dit quel mot de passe
 * ouvre un fichier chiffré, avec les mêmes refus.
 */
internal object DocumentOpener {
    private const val STANDARD = "Standard"
    private const val PUBLIC_KEY = "Adobe.PubSec"

    /**
     * La seule révision du gestionnaire standard où PdfBox passe le mot de passe par SASLprep (ISO 32000-2 §7.6.4.3.3 ;
     * `bipush 6` dans le bytecode de PdfBox-Android 2.0.27.0) : pas la 5, qui l'ignore.
     */
    private const val SASLPREP_REVISION = 6

    /** Les refus du seul mot de passe : le dictionnaire de chiffrement a été lu. */
    private val PASSWORD_REFUSALS = setOf(Refusal.PasswordRequired, Refusal.WrongPassword)

    /** [open], pour qui ne réécrit pas le document : un seul mot de passe. */
    fun open(channel: FileChannel, password: Password?, memory: PdfMemory, checkpoint: () -> Unit): Opening =
        open(channel, Passwords(password), memory, checkpoint)

    /**
     * Ouvre le PDF de [channel], qui appartient dès lors à l'ouverture : il est fermé ici sur tout chemin, sauf celui
     * du document ouvert, qui le fermera. [checkpoint] est appelé à chaque page lue, pour que l'ouverture d'un gros
     * fichier s'annule (§3), et une fois encore à la fin : il doit lever tant que la tâche est annulée
     * ([com.pdftech.pdf_tech.engine.job.JobScope.checkpoint]), car PdfBox ou le filet de [orIfMalformed] ont pu
     * avaler sa première exception. Ce qu'il lève sort d'ici, tout étant fermé.
     *
     * Les [passwords] donnés servent tous, ou le document est refusé ([EncryptionFacts.refusalOf]).
     *
     * @throws InputReadException le descripteur ne s'est pas lu, quoi que PdfBox en ait fait.
     * @throws DiskFullException la mémoire de travail a manqué de place sur le disque : jamais un refus ni un document
     *   ouvert, même si PdfBox l'a avalé (D-059).
     * @throws TooLargeException la mémoire de travail a atteint son plafond, avant le disque : de même (D-060,
     *   décision 4).
     * @throws IOException le descripteur ne donne pas sa taille, ou le dossier de [memory] ne s'emploie pas.
     */
    fun open(channel: FileChannel, passwords: Passwords, memory: PdfMemory, checkpoint: () -> Unit): Opening {
        val reads = ChannelReads()
        var scratch: WatchedScratch? = null
        var document: PDDocument? = null
        var opening: Opening? = null
        try {
            val source = ChannelRandomAccess(channel, reads, checkpoint)
            val streams = WatchedScratch(memory, checkpoint).also { scratch = it }
            val parser = FilterRecordingParser(source, passwords.opening?.text.orEmpty(), streams, checkpoint)
            val result = when (val refusal = parse(parser, passwords.opening)) {
                null -> {
                    val parsed = parser.pdDocument.also { document = it }
                    judged(parsed, passwords, ChannelBytes(channel, reads, checkpoint), checkpoint) { facts ->
                        OpenedDocument(parsed, facts, source, reads, channel, streams)
                    }
                }
                else -> Opening.Refused(refusal)
            }
            settle(checkpoint, reads, streams)
            opening = result
            return result
        } finally {
            if (opening !is Opening.Opened) closeTogether(document, channel, scratch)
        }
    }

    /**
     * La sonde de chiffrement (D-062, B.5, point 2) : l'analyse de PdfBox sur [channel] avec [password] (le mot de
     * passe vide s'il est nul), arrêtée une fois le déchiffrement préparé (la clé calculée, le mot de passe vérifié),
     * avant tout objet du document. Une seule : PdfBox y valide déjà la position de chaque objet de la table. Ce qu'elle
     * en conclut, [probeOf]. Ses refus sont ceux de [open] ; un fichier qu'elle ne lit pas ne se juge pas. [channel] lui
     * appartient, et se ferme ici sur tout chemin ; [memory] et [checkpoint], comme pour [open].
     *
     * @throws InputReadException le descripteur ne s'est pas lu, quoi que PdfBox en ait fait.
     * @throws DiskFullException la mémoire de travail a manqué de place sur le disque.
     * @throws TooLargeException la mémoire de travail a atteint son plafond, avant le disque.
     */
    fun probe(channel: FileChannel, password: Password?, memory: PdfMemory, checkpoint: () -> Unit): EncryptionProbe {
        val reads = ChannelReads()
        var scratch: WatchedScratch? = null
        var parser: FilterRecordingParser? = null
        try {
            val source = ChannelRandomAccess(channel, reads, checkpoint)
            val streams = WatchedScratch(memory, checkpoint).also { scratch = it }
            val parsing = FilterRecordingParser(source, password?.text.orEmpty(), streams, checkpoint, decryptionOnly = true)
            parser = parsing
            val refusal = parse(parsing, password)
            settle(checkpoint, reads, streams)
            return probeOf(parsing, password, refusal)
        } finally {
            closeTogether(parser?.parsed, channel, scratch)
        }
    }

    /**
     * Ce qu'une analyse a pu taire, relevé à sa fin, quoi qu'elle ait conclu : l'annulation que PdfBox ou le filet de
     * [orIfMalformed] ont avalée, l'erreur du descripteur ([reads]), le manque de place de [streams]. Le disque n'est
     * écrit que par la mémoire de travail : tout manque de place y est noté, qu'il ait fait échouer l'analyse, qu'il
     * l'ait fait mentir (un objet à `null`), ou rien.
     */
    private fun settle(checkpoint: () -> Unit, reads: ChannelReads, streams: WatchedScratch) {
        checkpoint()
        reads.failure?.let { throw it }
        streams.checkRoom()
    }

    /**
     * Ce que dit la sonde de [parser], analysé avec [password], refusé pour [refusal] (nul : passé). Le mot de passe vide
     * ne compte que comme mot de passe utilisateur, vérifié par le calcul public de PdfBox ([UserPassword]) : PdfBox
     * l'essaie d'abord comme propriétaire, PDFium jamais (D-061, E2), et PdfRenderer demande le mot de passe d'un
     * propriétaire vide sous un utilisateur qui ne l'est pas (`limites/chiffre-proprietaire-vide`). S'il ouvre, le
     * mot de passe donné n'y change rien. Une analyse illisible, ou qui n'a lu aucun chiffrement là où la chaîne en
     * nomme un (un `/Encrypt` perdu par la réparation), ne conclut rien : PdfRenderer en juge.
     */
    private fun probeOf(parser: FilterRecordingParser, password: Password?, refusal: Refusal?): EncryptionProbe {
        // Le dictionnaire de chiffrement se lit tel qu'il est : l'analyse a passé, ou seul le mot de passe a manqué.
        val emptyUserPassword = parser.emptyUserPassword.takeIf { refusal == null || refusal in PASSWORD_REFUSALS }
        return when {
            emptyUserPassword == null -> if (refusal == null || refusal == Refusal.Unreadable) {
                EncryptionProbe.Unread
            } else {
                EncryptionProbe.Refused(refusal)
            }
            emptyUserPassword -> EncryptionProbe.OpensWithoutPassword
            refusal != null -> EncryptionProbe.Refused(refusal)
            password == null -> EncryptionProbe.Refused(Refusal.PasswordRequired)
            else -> EncryptionProbe.OpensWithPassword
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
                refusalOf(parser.filter, parser.revision, parser.hasPerms, passwordGiven = password != null, failure.cause)
            }
        }

    /**
     * Le motif d'une analyse qui a levé une `IOException` de cause [cause] : le gestionnaire de chiffrement que demande
     * le fichier, [filter] (nul s'il n'en demande pas, ou s'il ne se lit pas), de révision [revision], le dit.
     *
     * En révision 6, PdfBox passe le mot de passe donné par SASLprep, qui refuse certains caractères (de contrôle, par
     * exemple) par une `IllegalArgumentException`, enveloppée dans l'`IOException` de l'ouverture (bytecode de
     * PdfBox-Android 2.0.27.0, `COSParser.prepareDecryption`). Un producteur conforme applique SASLprep à ses mots de
     * passe : celui-là n'est donc pas celui du fichier. Mais en révisions 5 et 6, `validatePerms` lève la même exception
     * quand `/Perms` manque (`Cipher.doFinal(null)` ; il n'attrape que `GeneralSecurityException`) : même le bon mot de
     * passe échoue alors, et le fichier est illisible. La cause n'est donc un refus de SASLprep qu'en révision 6, un mot
     * de passe donné, et `/Perms` présent ([hasPerms] : une chaîne, que lit `getPerms` ; D-062, précisions de B.5.3,
     * point 8). Un fichier mal formé dont la clé lèverait la même exception donnerait le même motif : un mot de passe
     * redemandé, jamais un document ouvert.
     */
    internal fun refusalOf(filter: String?, revision: Int, hasPerms: Boolean, passwordGiven: Boolean, cause: Throwable?): Refusal =
        when (filter) {
            null -> Refusal.Unreadable
            STANDARD -> {
                val refusedBySaslPrep = passwordGiven && revision == SASLPREP_REVISION && hasPerms &&
                    cause is IllegalArgumentException
                if (refusedBySaslPrep) Refusal.WrongPassword else Refusal.Unreadable
            }
            PUBLIC_KEY -> Refusal.CertificateEncryption
            else -> Refusal.UnknownEncryption
        }

    /**
     * [document], analysé, dont les octets sont [bytes] : ce qu'en fait [opened] avec ses faits ; refusé si le mot de passe
     * utilisateur de [passwords] n'est pas le sien, ou si une partie ne s'en lit pas. PdfBox décode encore des flux à la
     * demande, et en déborde : [open] ne rend ce refus qu'après la place vérifiée.
     */
    private fun judged(
        document: PDDocument,
        passwords: Passwords,
        bytes: ByteSource,
        checkpoint: () -> Unit,
        opened: (DocumentFacts) -> OpenedDocument,
    ): Opening = orIfMalformed(Opening.Refused(Refusal.Unreadable)) {
        try {
            when (val refusal = passwords.user?.let { EncryptionFacts.refusalOf(document, it) }) {
                null -> Opening.Opened(opened(DocumentFacts.read(document, passwords, bytes, checkpoint)))
                else -> Opening.Refused(refusal)
            }
        } catch (expected: IOException) {
            Opening.Refused(Refusal.Unreadable)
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
 *
 * Pour la sonde ([decryptionOnly] ; D-062, B.5, point 2), l'analyse s'arrête une fois le déchiffrement préparé : rien
 * de ce que `/Root` et `/Info` atteignent ne se charge, aucune page ne se parcourt. Elle garde aussi, pour la même
 * raison, si le mot de passe utilisateur vide ouvre le fichier ([emptyUserPassword]).
 */
private class FilterRecordingParser(
    source: RandomAccessRead,
    password: String,
    scratch: WatchedScratch,
    private val checkpoint: () -> Unit,
    private val decryptionOnly: Boolean = false,
) : PDFParser(source, password, scratch) {
    var filter: String? = null
        private set
    var revision: Int = 0
        private set

    /** Le dictionnaire de chiffrement lu a un `/Perms` que `getPerms` rend : une chaîne ([DocumentOpener.refusalOf]). */
    var hasPerms: Boolean = false
        private set

    /**
     * Sonde seule : le chiffrement lu s'ouvre avec le mot de passe utilisateur vide, vérifié pendant l'analyse, que
     * l'échec ferme ; nul si aucun chiffrement ne s'est lu, ou ne s'est calculé.
     */
    var emptyUserPassword: Boolean? = null
        private set

    /** Ce que PdfBox a lu, une fois l'analyse passée ; nul avant, et après un échec, qui l'a fermé (`PDFParser.parse`). */
    val parsed: COSDocument? get() = document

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
            // `retrieveTrailer` finit par préparer le déchiffrement sur ses deux chemins, la chaîne lue (`parseXref`) ou
            // reconstruite (`rebuildTrailer`) : lu dans le bytecode de PdfBox-Android 2.0.27.0.
            if (decryptionOnly) retrieveTrailer() else super.initialParse()
        } finally {
            // Le document est encore là : `PDFParser.parse` ne le ferme qu'à la sortie d'ici, sur une exception.
            val recorded = try {
                encryption
            } catch (expected: IOException) {
                null
            }
            filter = recorded?.filter
            revision = recorded?.revision ?: 0
            // Pas `getPerms`, qui lève sur un `/Perms` d'un autre type : rien ne doit lever ici.
            hasPerms = recorded?.cosObject?.getDictionaryObject(COSName.PERMS) is COSString
            if (decryptionOnly) emptyUserPassword = recorded?.let(::opensWithTheEmptyUserPassword)
        }
    }

    /**
     * [recorded] s'ouvre avec le mot de passe utilisateur vide ; nul si son dictionnaire ne se calcule pas : la sonde ne
     * sait pas. Le calcul est celui du gestionnaire standard : la sonde ne le lit que si l'analyse a passé, ou si seul
     * le mot de passe a manqué, ce que lui seul dit.
     */
    private fun opensWithTheEmptyUserPassword(recorded: PDEncryption): Boolean? =
        DocumentOpener.orIfMalformed(null) {
            try {
                UserPassword(document, recorded).opens("")
            } catch (expected: IOException) {
                null
            }
        }
}
