package com.pdftech.pdf_tech.engine.measure

import com.pdftech.pdf_tech.engine.document.meansOutOfMemory
import org.json.JSONObject

/**
 * Le besoin en tas d'un document (D-061, E3.3, précisions de conception, points 2 et 4) : le plus petit tas où ses deux
 * étapes finissent comme l'oracle le dit. Il se cherche par le lest : si le document passe sous `L` Mio de lest, et
 * manque de mémoire sous `L` + [STEP_MIB], son besoin vaut le tas moins `L`, à [STEP_MIB] près.
 */
internal object HeapNeed {
    /** La précision de la recherche, en Mio. */
    const val STEP_MIB = 4

    /** Ce qu'un essai sous lest a donné. */
    sealed interface Trial {
        /** L'issue est celle de l'oracle. */
        data object Passed : Trial

        /** Une étape a manqué de mémoire, ou le lest ne s'est pas pris. */
        data object OutOfMemory : Trial

        /** Une autre issue : le lest a changé autre chose que la mémoire. */
        data class Disturbed(val outcome: String) : Trial
    }

    /** La marge d'un document au plafond d'un seul plafond : la moitié du tas (D-057, point 10). */
    const val MARGIN_OF_TWO = 2

    /** La marge d'un document au plafond de deux plafonds à la fois : le tas entier (D-061, E3.5). */
    const val WHOLE_HEAP = 1

    /** Ce que la recherche a trouvé, sur un tas de `heapMiB` Mio ; en JSON, pour le résumé exporté. */
    sealed interface Need {
        /** Le besoin tient dans le tas divisé par [margin]. */
        fun holds(margin: Int): Boolean

        fun json(): JSONObject

        /** Le document passe sous [passingMiB] Mio de lest, et manque de mémoire sous [failingMiB]. */
        data class Measured(val heapMiB: Int, val passingMiB: Int, val failingMiB: Int) : Need {
            /** Le besoin, par excès : le tas moins le dernier lest qui passe. */
            val needMiB: Int get() = heapMiB - passingMiB

            override fun holds(margin: Int): Boolean = margin * needMiB <= heapMiB

            override fun json(): JSONObject = JSONObject().put("need_mib", needMiB).put("passing_ballast_mib", passingMiB)
                .put("failing_ballast_mib", failingMiB).put("margin_of_two", holds(MARGIN_OF_TWO))
        }

        /** Sans lest, il manque déjà de mémoire : son besoin dépasse le tas. */
        data object BeyondTheHeap : Need {
            override fun holds(margin: Int): Boolean = false

            override fun json(): JSONObject = JSONObject().put("beyond_the_heap", true).put("margin_of_two", false)
        }

        /** Sous [ballastMiB] Mio de lest, l'issue [outcome], qui n'est ni celle de l'oracle ni un manque de mémoire. */
        data class Disturbed(val ballastMiB: Int, val outcome: String) : Need {
            override fun holds(margin: Int): Boolean = false

            override fun json(): JSONObject = JSONObject().put("disturbed_at_ballast_mib", ballastMiB)
                .put("outcome", outcome)
        }
    }

    /**
     * Le besoin, sur un tas de [heapMiB] Mio, par des essais de [trial] sous un lest donné en Mio : d'abord sans lest,
     * puis par dichotomie entre le dernier lest qui passe et le premier qui échoue. Un lest de tout le tas ne peut pas
     * passer : il n'est jamais essayé.
     */
    fun search(heapMiB: Int, trial: (ballastMiB: Int) -> Trial): Need = when (val first = trial(0)) {
        Trial.Passed -> bisected(heapMiB, trial)
        Trial.OutOfMemory -> Need.BeyondTheHeap
        is Trial.Disturbed -> Need.Disturbed(0, first.outcome)
    }

    /** La dichotomie, d'un lest nul qui passe à tout le tas, qui ne peut pas passer. */
    private fun bisected(heapMiB: Int, trial: (ballastMiB: Int) -> Trial): Need {
        var passing = 0
        var failing = (heapMiB + STEP_MIB - 1) / STEP_MIB * STEP_MIB
        while (failing - passing > STEP_MIB) {
            val middle = (passing + failing) / 2 / STEP_MIB * STEP_MIB
            when (val result = trial(middle)) {
                Trial.Passed -> passing = middle
                Trial.OutOfMemory -> failing = middle
                is Trial.Disturbed -> return Need.Disturbed(middle, result.outcome)
            }
        }
        return Need.Measured(heapMiB, passing, failing)
    }

    /**
     * L'essai que dit la fiche d'une mesure prise sous lest. Le lest doit avoir été tenu pendant les étapes : le tas
     * échantillonné le compte. Sinon la recherche ne mesurerait rien, et l'essai est troublé. Un lest qui ne se prend
     * pas, ou une mesure qui manque de mémoire hors de ses tâches, n'a pas d'étape : l'essai manque de mémoire.
     */
    fun trialOf(fiche: JSONObject): Trial {
        val outcomes = Fiche.outcomes(fiche)
        val ballast = fiche.optLong(Fiche.BALLAST_MIB) * MIB
        val heap = Fiche.heapMax(fiche)
        return when {
            fiche.optBoolean(Fiche.BALLAST_REFUSED) -> Trial.OutOfMemory
            fiche.optBoolean(Fiche.MEASUREMENT_OUT_OF_MEMORY) -> Trial.OutOfMemory
            heap < ballast -> Trial.Disturbed("lest non tenu : tas de $heap octets au plus, sous $ballast de lest")
            Fiche.OUT_OF_MEMORY in outcomes -> Trial.OutOfMemory
            fiche.optBoolean(Fiche.ADMITTED) -> Trial.Passed
            else -> Trial.Disturbed(outcomes.joinToString(" puis "))
        }
    }

    /** Le tas du processus qui l'appelle, en Mio. */
    val heapMiB: Int get() = (Runtime.getRuntime().maxMemory() / MIB).toInt()

    /**
     * Le besoin de [work] dans le processus du test, celui du processus au repos compris : l'appelant le mesure de même, et le
     * retranche.
     */
    // TooGenericExceptionCaught : tout ce qui n'est pas un tas épuisé repart tel quel.
    @Suppress("TooGenericExceptionCaught")
    fun inThisProcess(work: () -> Unit): Need = search(heapMiB) { ballastMiB ->
        try {
            val ballast = List(ballastMiB) { ByteArray(MIB.toInt()) }
            work()
            // Relu après le travail : le lest reste tenu jusque-là.
            check(ballast.size == ballastMiB)
            Trial.Passed
        } catch (thrown: Throwable) {
            if (thrown.meansOutOfMemory()) Trial.OutOfMemory else throw thrown
        }
    }

    private const val MIB = 1L shl 20
}
