package com.pdftech.pdf_tech.engine.measure

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.document.disguisedOutOfMemory
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.measure.HeapNeed.Need
import com.pdftech.pdf_tech.engine.measure.HeapNeed.Trial
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test

/**
 * La recherche du besoin en tas (D-061, E3.3), sur des essais simulés : un document dont le besoin est connu passe sous
 * tout lest qui le lui laisse, et manque de mémoire sous les autres. Elle ne mesure rien : elle tourne partout, en CI.
 */
class HeapNeedTest {
    @Test
    fun eachNeedIsFoundWithinOneStepAboveItInAtMostSevenTrialsOnA256MibHeap() {
        (1..HEAP).forEach { need ->
            val tried = mutableListOf<Int>()
            val found = HeapNeed.search(HEAP) { ballast -> simulated(need, ballast).also { tried += ballast } }
            assertWithMessage("besoin $need").that(found).isInstanceOf(Need.Measured::class.java)
            val measured = found as Need.Measured
            assertWithMessage("besoin $need, trouvé ${measured.needMiB}").that(measured.needMiB - need)
                .isIn(0 until HeapNeed.STEP_MIB)
            assertWithMessage("besoin $need : ${measured.failingMiB} échoue, ${measured.passingMiB} passe")
                .that(measured.failingMiB - measured.passingMiB).isEqualTo(HeapNeed.STEP_MIB)
            assertWithMessage("besoin $need, essais $tried").that(tried.size).isAtMost(MAX_TRIALS)
            assertWithMessage("besoin $need, essais $tried").that(tried.first()).isEqualTo(0)
            assertWithMessage("besoin $need, essais $tried").that(tried.distinct()).hasSize(tried.size)
            tried.forEach { ballast ->
                assertWithMessage("besoin $need, lest $ballast").that(ballast % HeapNeed.STEP_MIB).isEqualTo(0)
                assertWithMessage("besoin $need, lest $ballast").that(ballast).isLessThan(HEAP)
            }
        }
    }

    @Test
    fun aHeapThatIsNotAMultipleOfTheStepIsSearchedUpToItsUpperStep() {
        val found = HeapNeed.search(ODD_HEAP) { ballast -> simulated(2, ballast, ODD_HEAP) }
        assertThat(found).isEqualTo(Need.Measured(ODD_HEAP, ODD_HEAP / 4 * 4, ODD_HEAP / 4 * 4 + 4))
    }

    @Test
    fun aDocumentThatFailsWithoutBallastIsBeyondTheHeap() {
        val tried = mutableListOf<Int>()
        val found = HeapNeed.search(HEAP) { ballast ->
            tried += ballast
            Trial.OutOfMemory
        }
        assertThat(found).isEqualTo(Need.BeyondTheHeap)
        assertThat(tried).containsExactly(0)
    }

    @Test
    fun anOutcomeOtherThanTheOraclesOrMemoryStopsTheSearchWhereItHappened() {
        assertThat(HeapNeed.search(HEAP) { Trial.Disturbed("refusé") }).isEqualTo(Need.Disturbed(0, "refusé"))
        val disturbed = HeapNeed.search(HEAP) { if (it == 0) Trial.Passed else Trial.Disturbed("plan autre") }
        assertThat(disturbed).isEqualTo(Need.Disturbed(HEAP / 2, "plan autre"))
    }

    @Test
    fun theMarginOfTwoHoldsUpToHalfTheHeapAndTheWholeHeapUpToIt() {
        assertThat(Need.Measured(HEAP, HEAP / 2, HEAP / 2 + 4).holds(HeapNeed.MARGIN_OF_TWO)).isTrue()
        assertThat(Need.Measured(HEAP, HEAP / 2 - 4, HEAP / 2).holds(HeapNeed.MARGIN_OF_TWO)).isFalse()
        assertThat(Need.Measured(HEAP, HEAP / 2 - 4, HEAP / 2).holds(HeapNeed.WHOLE_HEAP)).isTrue()
        assertThat(Need.Measured(HEAP, 0, 4).holds(HeapNeed.WHOLE_HEAP)).isTrue()
        assertThat(Need.BeyondTheHeap.holds(HeapNeed.WHOLE_HEAP)).isFalse()
        assertThat(Need.Disturbed(0, "refusé").holds(HeapNeed.WHOLE_HEAP)).isFalse()
    }

    @Test
    fun aFicheSaysWhatTheTrialGave() {
        assertThat(HeapNeed.trialOf(fiche("Done", "Done").put(Fiche.ADMITTED, true))).isEqualTo(Trial.Passed)
        assertThat(HeapNeed.trialOf(fiche("Done", Fiche.OUT_OF_MEMORY))).isEqualTo(Trial.OutOfMemory)
        assertThat(HeapNeed.trialOf(fiche(Fiche.OUT_OF_MEMORY))).isEqualTo(Trial.OutOfMemory)
        assertThat(HeapNeed.trialOf(JSONObject().put(Fiche.BALLAST_MIB, 64).put(Fiche.BALLAST_REFUSED, true)))
            .isEqualTo(Trial.OutOfMemory)
        assertThat(HeapNeed.trialOf(JSONObject().put(Fiche.BALLAST_MIB, 180).put(Fiche.MEASUREMENT_OUT_OF_MEMORY, true)))
            .isEqualTo(Trial.OutOfMemory)
        assertThat(HeapNeed.trialOf(fiche("Done", "Done").put(Fiche.ADMITTED, false)))
            .isEqualTo(Trial.Disturbed("Done puis Done"))
        assertThat(HeapNeed.trialOf(fiche("Done", Fiche.error(StackOverflowError::class.java))))
            .isEqualTo(Trial.Disturbed("Done puis ${Fiche.error(StackOverflowError::class.java)}"))
    }

    /** Un tas épuisé sous la forme qu'Android lui donne dans `String.getBytes` est un manque de mémoire (D-061, E5). */
    @Test
    fun aStageStoppedByALackOfMemoryInDisguiseRanOutOfMemory() {
        assertThat(Fiche.stopped(disguisedOutOfMemory())).isEqualTo(Fiche.OUT_OF_MEMORY)
        assertThat(HeapNeed.trialOf(fiche("Done", Fiche.stopped(disguisedOutOfMemory())))).isEqualTo(Trial.OutOfMemory)
        assertThat(Fiche.stopped(JobCancelledException())).isEqualTo(Fiche.CANCELLED)
        assertThat(Fiche.stopped(NullPointerException())).isEqualTo(Fiche.error(NullPointerException::class.java))
    }

    @Test
    fun aBallastTheSampledHeapDoesNotCountWasNotHeldAndDisturbsTheTrial() {
        val held = fiche("Done", "Done", heapMiB = 70).put(Fiche.BALLAST_MIB, 64).put(Fiche.ADMITTED, true)
        assertThat(HeapNeed.trialOf(held)).isEqualTo(Trial.Passed)
        val dropped = fiche("Done", "Done", heapMiB = 10).put(Fiche.BALLAST_MIB, 64).put(Fiche.ADMITTED, true)
        assertThat(HeapNeed.trialOf(dropped)).isInstanceOf(Trial.Disturbed::class.java)
        assertThat((HeapNeed.trialOf(dropped) as Trial.Disturbed).outcome).startsWith("lest non tenu")
    }

    private companion object {
        const val HEAP = 256
        const val ODD_HEAP = 190
        const val MAX_TRIALS = 7

        /** Un document qui a besoin de [need] Mio : il passe tant que le lest les lui laisse. */
        fun simulated(need: Int, ballast: Int, heap: Int = HEAP): Trial =
            if (heap - ballast >= need) Trial.Passed else Trial.OutOfMemory

        /** Une fiche dont les étapes ont fini sur [outcomes], le tas échantillonné à [heapMiB] Mio au plus haut. */
        fun fiche(vararg outcomes: String, heapMiB: Long = 1): JSONObject = JSONObject().apply {
            Stage.entries.zip(outcomes).forEach { (stage, outcome) ->
                val segment = JSONObject().put(Fiche.HEAP_MAX, heapMiB shl 20)
                put(stage.name, JSONObject().put(Fiche.OUTCOME, outcome).put(Fiche.SEGMENTS, JSONArray(listOf(segment))))
            }
        }
    }
}
