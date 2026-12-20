package com.pdftech.pdf_tech.engine.service

import androidx.test.platform.app.InstrumentationRegistry
import com.pdftech.pdf_tech.engine.contract.RenderOnlyReason
import com.pdftech.pdf_tech.engine.contract.SessionState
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
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val files = JSONObject(assets.open("analyse.json").use { String(it.readBytes()) }).getJSONObject("files")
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
    private val pages = json.optLong("pages")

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

    private companion object {
        val TOO_LARGE = SessionState.RenderOnly(RenderOnlyReason.TOO_LARGE)
        val UNREADABLE = SessionState.RenderOnly(RenderOnlyReason.UNREADABLE)
        val RANKS = SessionState.RenderOnly(RenderOnlyReason.RANKS)
    }
}
