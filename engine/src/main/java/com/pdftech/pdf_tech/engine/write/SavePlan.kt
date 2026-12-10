package com.pdftech.pdf_tech.engine.write

import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.SaveMode
import com.pdftech.pdf_tech.engine.document.Verdict
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.PDEncryption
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
     * @throws com.pdftech.pdf_tech.engine.document.DiskFullException la mémoire de travail a manqué de place, même si
     *   PdfBox l'a avalé (D-059) : de même.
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
        opened.checkRoom()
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
     * Ce que l'enregistrement de [opened] selon [mode] écrira au plus, en octets (R-20, D-059), mesuré avant que l'outil
     * ne le modifie. La sortie n'en dépasse pas ([PendingOutput]) ; un disque qui se remplit malgré tout est l'échec
     * `StorageFull`.
     * - incrémental : les [inputBytes] octets de l'entrée, recopiés en tête, puis la révision de l'outil, au plus
     *   [revisionBytes] ;
     * - complet : ce que `COSWriter` écrira du document ([WrittenSize]), rechiffré si l'entrée l'était, plus ce que
     *   l'outil y ajoute, au plus [revisionBytes]. [checkpoint] à chaque valeur.
     */
    fun outputBytes(
        opened: OpenedDocument,
        mode: SaveMode,
        inputBytes: Long,
        revisionBytes: Long,
        checkpoint: () -> Unit,
    ): Long = revisionBytes plusSaturated when (mode) {
        SaveMode.INCREMENTAL -> inputBytes
        SaveMode.FULL ->
            WrittenSize.ofFullSave(opened.document.document, opened.facts.encryption != null, checkpoint)
    }

    /** `/UR3` et `/UR` retirés de `/Perms`, et `/Perms` s'il n'y reste rien (D-019, pratique recommandée par PdfBox). */
    private fun removeUsageRights(document: PDDocument) {
        val catalog = document.documentCatalog.cosObject
        val permissions = catalog.getCOSDictionary(COSName.PERMS) ?: return
        USAGE_RIGHTS.forEach(permissions::removeItem)
        if (permissions.size() == 0) catalog.removeItem(COSName.PERMS)
    }

    private val USAGE_RIGHTS = listOf(COSName.getPDFName("UR3"), COSName.getPDFName("UR"))
}
