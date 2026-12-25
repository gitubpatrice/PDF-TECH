package com.pdftech.pdf_tech.engine.measure

import com.pdftech.pdf_tech.engine.document.meansOutOfMemory
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import org.json.JSONObject

/**
 * Les clés de la fiche d'une mesure que le service écrit et que les tests relisent (D-061, E3). Le reste de la fiche
 * n'est lu que par `tools/mesures_pivoter.py`.
 */
internal object Fiche {
    /** L'issue de la tâche est celle de l'oracle ; absente si elle a été annulée ou a planté. */
    const val ADMITTED = "admitted"

    /** L'issue d'une étape, telle quelle, ou [CANCELLED], ou l'erreur qui l'a arrêtée ([error]). */
    const val OUTCOME = "outcome"

    const val CANCELLED = "annulée"

    /** Ce qu'une étape a levé, hors annulation, ses causes et le haut de leur pile ; absente sinon. */
    const val TRACE = "trace"

    /** L'empreinte de l'entrée que le plan garde, « taille sha256 » (E3.4) ; absente sans plan. */
    const val FINGERPRINT = "fingerprint"

    /** La livraison de l'entrée ([Delivery], E3.4). */
    const val DELIVERY = "delivery"

    /** Le tas du processus de mesure, `Runtime.maxMemory()`, en octets. */
    const val MAX_MEMORY = "max_memory"

    /** Les segments d'une étape, chacun avec [HEAP_MAX], le tas échantillonné au plus haut, en octets. */
    const val SEGMENTS = "segments"

    const val HEAP_MAX = "heap_max"

    /** Le lest demandé, en Mio (E3.3) : 0 pour une mesure ordinaire. Le script refuse une fiche prise sous lest. */
    const val BALLAST_MIB = "ballast_mib"

    /** La mémoire principale de PdfBox, en Mio (D-062, C.3.1). */
    const val MAIN_MEMORY_MIB = "main_memory_mib"

    /** Le lest tenu pendant la mesure, en octets. */
    const val BALLAST_BYTES = "ballast_bytes"

    /** Le lest n'a pas pu se prendre : le tas ne le laissait pas, et rien n'a été mesuré. */
    const val BALLAST_REFUSED = "ballast_refused"

    /**
     * La mesure a manqué de mémoire hors des tâches de ses étapes, dans sa propre tenue (le scope, l'échantillonneur),
     * sous lest : ses étapes sont perdues, et la fiche n'en a aucune.
     */
    const val MEASUREMENT_OUT_OF_MEMORY = "measurement_out_of_memory"

    /** Une étape arrêtée par un manque de mémoire. */
    val OUT_OF_MEMORY = error(OutOfMemoryError::class.java)

    /** L'issue d'une étape arrêtée par [kind]. */
    fun error(kind: Class<out Throwable>) = "erreur : ${kind.name}"

    /**
     * L'issue d'une étape arrêtée par [thrown] : [CANCELLED], [OUT_OF_MEMORY] pour un tas épuisé sous toute forme, comme
     * la voie « outil » le dit (`meansOutOfMemory` ; D-061, E5), sinon [error]. La pile de [thrown] reste dans [TRACE].
     */
    fun stopped(thrown: Throwable): String = when {
        thrown is JobCancelledException -> CANCELLED
        thrown.meansOutOfMemory() -> OUT_OF_MEMORY
        else -> error(thrown.javaClass)
    }

    /** L'analyse d'une session, l'étape unique de sa mesure (D-062, C.3.1), écrite comme une [Stage] de l'outil. */
    const val ANALYSIS = "ANALYSIS"

    /** Ce que dure une étape, en nanosecondes. */
    const val NANOS = "nanos"

    /** Les étapes de [fiche] qui ont tourné, dans leur ordre. */
    private fun steps(fiche: JSONObject): List<JSONObject> =
        (Stage.entries.map(Stage::name) + ANALYSIS).mapNotNull(fiche::optJSONObject)

    /** Les issues des étapes de [fiche], dans leur ordre. */
    fun outcomes(fiche: JSONObject): List<String> = steps(fiche).map { it.optString(OUTCOME) }

    /** Le tas échantillonné au plus haut sur les étapes de [fiche], en octets ; 0 sans étape. */
    fun heapMax(fiche: JSONObject): Long = steps(fiche)
        .flatMap { stage -> stage.getJSONArray(SEGMENTS).let { segments -> List(segments.length(), segments::getJSONObject) } }
        .maxOfOrNull { it.getLong(HEAP_MAX) } ?: 0
}
