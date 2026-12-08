package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.io.RandomAccessRead
import com.tom_roush.pdfbox.io.ScratchFile
import com.tom_roush.pdfbox.pdfparser.PDFParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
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
    private val channel: FileChannel,
    private val scratch: ScratchFile,
) : AutoCloseable {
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
 * Un document dont les faits ne se lisent pas est refusé comme illisible : sans eux, aucune garde ne peut juger ce
 * qu'un outil lui ferait. Une erreur de lecture du descripteur donne le même refus.
 */
internal object DocumentOpener {
    private const val STANDARD = "Standard"
    private const val PUBLIC_KEY = "Adobe.PubSec"

    /**
     * Ouvre le PDF de [channel], qui appartient dès lors à l'ouverture : il est fermé ici sur tout chemin, sauf celui
     * du document ouvert, qui le fermera. [checkpoint] est appelé à chaque page lue, pour que l'ouverture d'un gros
     * fichier s'annule (§3) : ce qu'il lève sort d'ici, tout étant fermé.
     *
     * @throws IOException le descripteur ou le dossier de [memory] ne s'emploient pas : rien du document.
     */
    fun open(channel: FileChannel, password: Password?, memory: MemoryUsageSetting, checkpoint: () -> Unit): Opening {
        var scratch: ScratchFile? = null
        var document: PDDocument? = null
        var opening: Opening? = null
        try {
            val source = ChannelRandomAccess(channel, checkpoint)
            val streams = ScratchFile(memory).also { scratch = it }
            val parser = FilterRecordingParser(source, password?.text.orEmpty(), streams)
            opening = when (val refusal = parse(parser, password)) {
                null -> {
                    val parsed = parser.pdDocument.also { document = it }
                    when (val facts = factsOf(parsed, password, channel, checkpoint)) {
                        null -> Opening.Refused(Refusal.Unreadable)
                        else -> Opening.Opened(OpenedDocument(parsed, facts, channel, streams))
                    }
                }
                else -> Opening.Refused(refusal)
            }
            return opening
        } finally {
            if (opening !is Opening.Opened) closeTogether(document, channel, scratch)
        }
    }

    /** Analyse le fichier ; nul s'il s'ouvre, sinon le motif du refus. */
    private fun parse(parser: FilterRecordingParser, password: Password?): Refusal? = try {
        parser.parse()
        null
    } catch (expected: InvalidPasswordException) {
        if (password == null) Refusal.PasswordRequired else Refusal.WrongPassword
    } catch (expected: IOException) {
        // Le gestionnaire de chiffrement que demande le fichier dit pourquoi.
        when (parser.filter) {
            null, STANDARD -> Refusal.Unreadable
            PUBLIC_KEY -> Refusal.CertificateEncryption
            else -> Refusal.UnknownEncryption
        }
    }

    /** Les faits de [document], relus dans [channel] pour la structure ; nul si une partie ne s'en lit pas. */
    private fun factsOf(
        document: PDDocument,
        password: Password?,
        channel: FileChannel,
        checkpoint: () -> Unit,
    ): DocumentFacts? = try {
        DocumentFacts.read(document, password, ChannelBytes(channel, checkpoint))
    } catch (expected: IOException) {
        null
    }
}

/**
 * Le document (s'il y en a un), le descripteur, puis la mémoire de travail (s'il y en a une), chacun fermé même si
 * le précédent lève. Fermer deux fois ne fait rien : PdfBox ferme déjà sa source et sa mémoire avec son document.
 */
private fun closeTogether(document: PDDocument?, channel: FileChannel, scratch: ScratchFile?) {
    try {
        document?.close()
    } finally {
        try {
            channel.close()
        } finally {
            scratch?.close()
        }
    }
}

/**
 * Le parseur de PdfBox, qui garde le nom du gestionnaire de chiffrement que demande le fichier quand l'ouverture
 * échoue : `PDFParser.parse` ferme et oublie son document sur toute exception, et avec lui le dictionnaire de
 * chiffrement que lit `getEncryption`, lu ici avant, dans la même analyse. Read Files Tech, même fichier (D-016).
 */
private class FilterRecordingParser(source: RandomAccessRead, password: String, scratch: ScratchFile) :
    PDFParser(source, password, scratch) {
    var filter: String? = null
        private set

    override fun initialParse() {
        try {
            super.initialParse()
        } catch (e: IOException) {
            filter = try {
                encryption?.filter
            } catch (expected: IOException) {
                null
            }
            throw e
        }
    }
}
