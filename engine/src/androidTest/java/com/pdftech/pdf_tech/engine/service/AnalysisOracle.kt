package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.contract.RenderOnlyReason
import com.pdftech.pdf_tech.engine.contract.SessionState
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.ToolLimits
import org.json.JSONObject

/**
 * L'oracle de l'analyse d'une session sur le corpus entier (D-062, B.4, point 12) : `corpus/analyse.json`, écrit hors
 * du moteur par `tools/make_oracle_analyse.py`, asset de l'APK de test. Par fichier, ce qui décide l'issue de son
 * analyse ; l'issue elle-même se calcule sous les plafonds en vigueur sur l'appareil ([AnalysisFacts.expectedUnder]).
 */
internal object AnalysisOracle {
    /** Les faits de chaque fichier, par son nom dans le corpus (`reel/…` pour le corpus réel). */
    val files: Map<String, AnalysisFacts> by lazy {
        val files = Corpus.oracle("analyse.json").getJSONObject("files")
        files.keys().asSequence().associateWith { AnalysisFacts(files.getJSONObject(it)) }
    }
}

/** Ce que l'oracle dit d'un fichier ; hors de [session], rien d'autre. */
internal class AnalysisFacts(json: JSONObject) {
    /** Une session s'ouvre sans mot de passe : PdfRenderer ouvre le fichier, ou la copie réécrite le montre (B.5.3). */
    private val session = json.getBoolean("session")
    private val bytes = json.optLong("bytes")
    private val encrypted = json.optBoolean("encrypted")

    /** Les bornes basse et haute du compte d'objets de la passe d'avant PdfBox. */
    private val objects = json.optJSONArray("objects")?.let { it.getLong(0)..it.getLong(1) }
    private val pdfBoxOpens = json.optBoolean("pdfbox")
    private val regular = json.optBoolean("regular")

    /** Les places de l'arbre des pages, si PdfBox ouvre le fichier. */
    val pages = json.optLong("pages")

    /** Les pages, de 0, dont une annotation montrée a une apparence : hors des champs de formulaire, et eux seuls. */
    private val markup = json.pagesOf("markup")
    private val fields = json.pagesOf("fields")

    /** Celles qui ont un calque sur un appareil dont PdfRenderer dessine lui-même les champs, ou non ([drawsFields]). */
    fun annotatedPages(drawsFields: Boolean): Set<Int> = if (drawsFields) markup else markup + fields

    /**
     * L'issue de l'analyse sous [limits], dans l'ordre du code ; nulle si aucune session ne s'ouvre. La passe d'avant
     * PdfBox, puis l'ouverture, puis les pages, puis les rangs. Un plafond d'objets entre les bornes de l'oracle ne se
     * juge pas : le test échoue en le disant, jamais il ne passe à vide.
     */
    fun expectedUnder(limits: ToolLimits): SessionState? = when {
        !session -> null
        !admittedUnder(limits) -> TOO_LARGE
        !pdfBoxOpens -> UNREADABLE
        pages > limits.pages.ceiling -> TOO_LARGE
        !regular -> RANKS
        else -> SessionState.Analysed
    }

    private fun admittedUnder(limits: ToolLimits): Boolean {
        val bounds = checkNotNull(objects) { "une session sans compte d'objets dans l'oracle" }
        val ceiling = limits.objects.ceiling
        check(bounds.first > ceiling || bounds.last <= ceiling) { "plafond de $ceiling objets entre les bornes $bounds" }
        val encryptedTooLarge = encrypted && bytes > limits.encryptedInputBytes.ceiling
        return bytes <= limits.inputBytes.ceiling && !encryptedTooLarge && bounds.first <= ceiling
    }

    private fun JSONObject.pagesOf(kind: String): Set<Int> =
        optJSONArray(kind)?.let { pages -> (0 until pages.length()).map(pages::getInt).toSet() }.orEmpty()

    private companion object {
        val TOO_LARGE = SessionState.RenderOnly(RenderOnlyReason.TOO_LARGE)
        val UNREADABLE = SessionState.RenderOnly(RenderOnlyReason.UNREADABLE)
        val RANKS = SessionState.RenderOnly(RenderOnlyReason.RANKS)
    }
}
