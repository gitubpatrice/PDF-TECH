package com.pdftech.pdf_tech.engine.write

import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.SaveMode
import com.pdftech.pdf_tech.engine.document.Verdict
import com.pdftech.pdf_tech.engine.document.plusSaturated
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.PDEncryption
import java.io.OutputStream

/**
 * Enregistre un document modifié selon le mode que la garde a choisi (D-049, D-057, docs/03-ARCHITECTURE.md §6) : il
 * l'exécute, il ne le redécide pas. Seul chemin par lequel un outil sur un document écrit : l'outil ne donne que ce
 * qu'il en fait ([Edit]), et ne voit ni le mode, ni la sortie.
 *
 * - **Complet** : la modification ; puis `/UR3` et `/UR` retirés si les termes disent les droits d'usage perdus ; puis,
 *   si l'entrée était chiffrée, un rechiffrement en AES-256, dictionnaire neuf, avec ses deux mots de passe et les
 *   droits de l'utilisateur réécrits un à un ; enfin [FullWriter], qui écrit une table classique.
 * - **Incrémental** : ce que l'outil annonce changer ([Revision]) et ce que cela fera écrire, l'empreinte des objets
 *   avant ([ChangeTracker]), la modification, les objets changés, qui ne doivent rien faire écrire d'autre (D-060,
 *   décision 7), puis [IncrementalWriter], qui recopie en tête les octets mêmes que l'analyse a lus et jugés. Le
 *   chiffrement reste celui de l'entrée.
 *
 * Repris du prototype (`save/DocumentSaver.kt`, P6), sans ce que fait désormais la garde.
 */
internal object SavePlan {

    /**
     * Applique la modification de [edit] à [opened], puis l'écrit dans [output] selon le mode et les termes que la garde
     * lui a donnés ([verdict]). [scope] est appelé pendant l'empreinte des objets, pour qu'un gros document s'annule, et
     * reçoit les empreintes prises et l'écriture, dans les unités de [SaveSize.writeUnits].
     *
     * @throws IllegalStateException en incrémental, la modification a fait écrire plus que l'outil ne l'annonçait :
     *   un défaut de l'outil, rien n'est écrit.
     * @throws com.pdftech.pdf_tech.engine.document.InputReadException une lecture de l'entrée a échoué, même si PdfBox
     *   l'a rattrapée : ce qu'il en a fait ne doit pas devenir une sortie.
     * @throws com.pdftech.pdf_tech.engine.document.DiskFullException la mémoire de travail a manqué de place sur le
     *   disque, même si PdfBox l'a avalé (D-059) : de même.
     * @throws com.pdftech.pdf_tech.engine.document.TooLargeException la mémoire de travail a atteint son plafond, même
     *   avalé (D-060, décision 4) : de même. La sortie n'est donc jamais nommée avant que la place soit relevée.
     */
    fun save(opened: OpenedDocument, verdict: Verdict.Allowed, edit: Edit, output: OutputStream, scope: SaveScope) {
        when (verdict.mode) {
            SaveMode.FULL -> full(opened, verdict.terms, edit.apply, output, scope)
            SaveMode.INCREMENTAL -> incremental(opened, edit, output, scope)
        }
        opened.checkReads()
        opened.checkRoom()
    }

    private fun full(
        opened: OpenedDocument,
        terms: PlanTerms,
        modify: (PDDocument) -> Unit,
        output: OutputStream,
        scope: SaveScope,
    ) {
        val document = opened.document
        modify(document)
        if (Consequence.UsageRightsLost in terms.consequences) removeUsageRights(document)
        opened.facts.encryption?.let { encryption ->
            val reencryption = checkNotNull(encryption.reencryption) { "réécrit, un document chiffré se rechiffre" }
            // Un dictionnaire neuf : rien de l'ancien chiffrement n'y reste (filtres, longueur, révision).
            document.setEncryptionDictionary(PDEncryption())
            document.protect(reencryption.policy())
        }
        FullWriter.write(document, output, scope::written)
    }

    private fun incremental(opened: OpenedDocument, edit: Edit, output: OutputStream, scope: SaveScope) {
        val document = opened.document
        val before = ObjectGraph.of(document.document, edit.revision.touched, scope::checkpoint)
        val predicted = ChangeTracker.predicted(before)
        val tracker = ChangeTracker.snapshot(before, scope::checkpoint)
        scope.fingerprinted()
        edit.apply(document)
        val changes = tracker.changes(ObjectGraph.of(document.document, emptyList(), scope::checkpoint), scope::checkpoint)
        check(predicted.covers(changes)) { "la modification fait écrire des objets que l'outil n'a pas annoncés" }
        scope.compared()
        IncrementalWriter.write(document, opened.source, changes.dictionaries, output, scope::written)
    }

    /**
     * Ce que l'enregistrement de [opened] selon [mode] écrira au plus (R-20, D-059, D-060), mesuré avant que l'outil ne
     * le modifie, sans rien écrire. La sortie n'en dépasse pas ([PendingOutput]) ; un disque qui se remplit malgré tout
     * est l'échec `StorageFull`. Chiffré si l'entrée l'était, et plus ce que l'outil ajoute ([Revision.addedBytes]) :
     * - incrémental : les [inputBytes] octets de l'entrée, recopiés en tête, puis la révision que fait écrire ce que
     *   l'outil annonce changer ([WrittenSize.ofRevision]), que `COSWriter` tient en mémoire ;
     * - complet : ce que `COSWriter` écrira du document ([WrittenSize.ofFullSave]), au fil de la sortie.
     *
     * [checkpoint] à chaque valeur.
     */
    fun measure(opened: OpenedDocument, mode: SaveMode, inputBytes: Long, revision: Revision, checkpoint: () -> Unit): SaveSize {
        val document = opened.document.document
        val encrypts = opened.facts.encryption != null
        return when (mode) {
            SaveMode.INCREMENTAL -> {
                val graph = ObjectGraph.of(document, revision.touched, checkpoint)
                val predicted = ChangeTracker.predicted(graph)
                val written = WrittenSize.ofRevision(document, graph, predicted, encrypts, checkpoint)
                SaveSize.ofRevision(inputBytes, written plusSaturated revision.addedBytes)
            }
            SaveMode.FULL -> {
                val written = WrittenSize.ofFullSave(document, encrypts, checkpoint = checkpoint)
                SaveSize.ofRewrite(written.bytes plusSaturated revision.addedBytes, written.objects)
            }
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
}

/**
 * Ce qu'un enregistrement écrira au plus ([SavePlan.measure]) : [outputBytes] en tout, dont [revisionBytes] que
 * `COSWriter` tient en mémoire avant de les écrire (la révision d'un ajout incrémental, qu'il écrit dans un
 * `ByteArrayOutputStream` puis recopie ; rien d'une réécriture complète). Le plafond de la révision le lit (R-13).
 *
 * [writeUnits] est le total de la progression de l'écriture (D-060, décision 8) : les octets d'un ajout, que l'entrée
 * recopiée fait avancer peu à peu ; les objets d'une réécriture, dont une borne en octets, qui vaut jusqu'à trois fois
 * l'écrit, figerait la progression vers son tiers.
 */
internal class SaveSize private constructor(val outputBytes: Long, val revisionBytes: Long, val writeUnits: Long) {
    companion object {
        /** Un ajout : les [inputBytes] octets de l'entrée, puis une révision de [revisionBytes] octets. */
        fun ofRevision(inputBytes: Long, revisionBytes: Long): SaveSize {
            val outputBytes = inputBytes plusSaturated revisionBytes
            return SaveSize(outputBytes, revisionBytes, writeUnits = outputBytes)
        }

        /** Une réécriture complète de [outputBytes] octets, en [objects] objets. */
        fun ofRewrite(outputBytes: Long, objects: Long) = SaveSize(outputBytes, revisionBytes = 0, writeUnits = objects)
    }
}
