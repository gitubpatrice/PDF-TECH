package com.pdftech.pdf_tech.engine.write

import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.SaveMode
import com.pdftech.pdf_tech.engine.document.Verdict
import com.pdftech.pdf_tech.engine.document.meansDiskFull
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.PDEncryption
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Enregistre un document modifié selon le mode que la garde a choisi (D-049, D-057, docs/03-ARCHITECTURE.md §6) : il
 * l'exécute, il ne le redécide pas. Seul chemin par lequel un outil sur un document écrit : l'outil ne donne que sa
 * modification ([modify]), et ne voit ni le mode, ni la sortie.
 *
 * - **Complet** : la modification ; puis `/UR3` et `/UR` retirés si les termes disent les droits d'usage perdus ; puis,
 *   si l'entrée était chiffrée, un rechiffrement en AES-256, dictionnaire neuf, avec ses deux mots de passe et les
 *   droits de l'utilisateur réécrits un à un ; enfin [FullWriter], qui écrit une table classique.
 * - **Incrémental** : l'empreinte des objets avant ([ChangeTracker]), la modification, les objets changés, puis
 *   [IncrementalWriter], qui recopie en tête les octets mêmes que l'analyse a lus et jugés. Le chiffrement reste celui
 *   de l'entrée.
 *
 * Repris du prototype (`save/DocumentSaver.kt`, P6), sans ce que fait désormais la garde.
 */
internal object SavePlan {

    /**
     * Applique [modify] à [opened], puis l'écrit dans [output] selon le mode et les termes que la garde lui a donnés
     * ([verdict]). [checkpoint] est appelé pendant l'empreinte des objets, pour qu'un gros document s'annule.
     *
     * @throws com.pdftech.pdf_tech.engine.document.InputReadException une lecture de l'entrée a échoué, même si PdfBox
     *   l'a rattrapée : ce qu'il en a fait ne doit pas devenir une sortie.
     */
    fun save(
        opened: OpenedDocument,
        verdict: Verdict.Allowed,
        modify: (PDDocument) -> Unit,
        output: OutputStream,
        checkpoint: () -> Unit,
    ) {
        when (verdict.mode) {
            SaveMode.FULL -> full(opened, verdict.terms, modify, output)
            SaveMode.INCREMENTAL -> incremental(opened, modify, output, checkpoint)
        }
        opened.checkReads()
    }

    private fun full(opened: OpenedDocument, terms: PlanTerms, modify: (PDDocument) -> Unit, output: OutputStream) {
        val document = opened.document
        modify(document)
        if (Consequence.UsageRightsLost in terms.consequences) removeUsageRights(document)
        opened.facts.encryption?.let { encryption ->
            val reencryption = checkNotNull(encryption.reencryption) { "réécrit, un document chiffré se rechiffre" }
            // Un dictionnaire neuf : rien de l'ancien chiffrement n'y reste (filtres, longueur, révision).
            document.setEncryptionDictionary(PDEncryption())
            document.protect(reencryption.policy())
        }
        FullWriter.write(document, output)
    }

    private fun incremental(
        opened: OpenedDocument,
        modify: (PDDocument) -> Unit,
        output: OutputStream,
        checkpoint: () -> Unit,
    ) {
        val document = opened.document
        val tracker = ChangeTracker.snapshot(document.document.objects, checkpoint)
        modify(document)
        val changes = tracker.changes(document.document.objects, checkpoint)
        IncrementalWriter.write(document, opened.source, changes.dictionaries, output)
    }

    /**
     * Ce que l'enregistrement de [opened] selon [mode] écrira au plus, en octets (R-20, D-057) : une anticipation, pas
     * une garantie, d'où l'échec `StorageFull` en filet.
     * - incrémental : les [inputBytes] octets de l'entrée, recopiés en tête, puis la révision de l'outil, au plus
     *   [revisionBytes] ;
     * - complet : les octets de l'entrée, ce qu'ajoute l'outil, puis le contenu décodé des flux d'objets, que PdfBox 2.0
     *   réécrit hors flux, et une marge par objet ([PER_OBJECT_BYTES]). Les flux d'objets se décodent en entier :
     *   [checkpoint] à chaque morceau.
     */
    fun outputBytes(
        opened: OpenedDocument,
        mode: SaveMode,
        inputBytes: Long,
        revisionBytes: Long,
        checkpoint: () -> Unit,
    ): Long = inputBytes + revisionBytes + when (mode) {
        SaveMode.INCREMENTAL -> 0
        SaveMode.FULL -> {
            val document = opened.document.document
            val objectStreams = document.getObjectsByType(COSName.OBJ_STM).mapNotNull { it.`object` as? COSStream }
            objectStreams.sumOf { decodedBytes(it, checkpoint) } + document.xrefTable.size * PER_OBJECT_BYTES
        }
    }

    /**
     * Les octets décodés de [stream] ; ses octets tels quels s'il ne se décode pas : PdfBox n'en a tiré aucun objet, et
     * ne peut au plus que le recopier. Le décodage passe par la mémoire de travail : un disque plein en sort.
     */
    private fun decodedBytes(stream: COSStream, checkpoint: () -> Unit): Long = try {
        stream.createInputStream().use { input -> lengthOf(input, checkpoint) }
    } catch (failure: IOException) {
        if (failure.meansDiskFull()) throw failure
        stream.length
    }

    /** Les octets que rend [input] jusqu'à sa fin, lus par morceaux, [checkpoint] à chacun. */
    private fun lengthOf(input: InputStream, checkpoint: () -> Unit): Long {
        val buffer = ByteArray(DECODING_CHUNK_BYTES)
        var total = 0L
        while (true) {
            checkpoint()
            val read = input.read(buffer)
            if (read < 0) return total
            total += read
        }
    }

    /** `/UR3` et `/UR` retirés de `/Perms`, et `/Perms` s'il n'y reste rien (D-019, pratique recommandée par PdfBox). */
    private fun removeUsageRights(document: PDDocument) {
        val catalog = document.documentCatalog.cosObject
        val permissions = catalog.getCOSDictionary(COSName.PERMS) ?: return
        USAGE_RIGHTS.forEach(permissions::removeItem)
        if (permissions.size() == 0) catalog.removeItem(COSName.PERMS)
    }

    private val USAGE_RIGHTS = listOf(COSName.getPDFName("UR3"), COSName.getPDFName("UR"))

    /**
     * Ce qu'une réécriture complète ajoute au plus à un objet : son entrée de table classique (20 octets), ses mots
     * `N G obj` et `endobj`, et, rechiffré en AES, le vecteur d'initialisation et le bourrage de chacun de ses flux et
     * chaînes. Une chaîne binaire, que PdfBox écrit en hexadécimal, peut doubler : la marge ne le couvre pas pour de
     * longues chaînes, rares.
     */
    private const val PER_OBJECT_BYTES = 100L

    private const val DECODING_CHUNK_BYTES = 64 * 1024
}
