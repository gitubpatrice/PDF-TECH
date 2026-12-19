package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * La place analysée du processus (D-062, B.4, point 3) : une seule, rendue par son seul tenant ; attendue derrière un
 * tenant qui s'en va, refusée sans attendre derrière un tenant qui reste. `SessionAnalysisTest` l'éprouve d'un
 * processus à l'autre.
 */
class AnalysedPlaceTest {
    private val place = AnalysedPlace()
    private val never = { false }

    @Test
    fun `a free place is taken by its first taker`() {
        assertThat(place.take(Taker(), WAIT_MILLIS, never)).isTrue()
    }

    @Test
    fun `a place held by a taker that stays is refused without waiting`() {
        place.take(Taker(), 0, never)

        val waited = elapsedMillis { assertThat(place.take(Taker(), WAIT_MILLIS, never)).isFalse() }

        assertThat(waited).isLessThan(SHORT_MILLIS)
    }

    @Test
    fun `a place held by a taker that leaves is waited for, and taken once given back`() {
        val leaving = Taker(leaving = true)
        place.take(leaving, 0, never)
        val giver = thread {
            Thread.sleep(SHORT_MILLIS)
            place.give(leaving)
        }

        val taker = Taker()
        val waited = elapsedMillis { assertThat(place.take(taker, WAIT_MILLIS, never)).isTrue() }
        giver.join()

        assertThat(waited).isAtLeast(SHORT_MILLIS)
        assertThat(waited).isLessThan(WAIT_MILLIS)
        // La place est au nouveau tenant : un autre ne la prend pas.
        assertThat(place.take(Taker(), 0, never)).isFalse()
    }

    @Test
    fun `a place that a leaving taker keeps is refused once the wait is over`() {
        place.take(Taker(leaving = true), 0, never)

        val waited = elapsedMillis { assertThat(place.take(Taker(), SHORT_MILLIS, never)).isFalse() }

        assertThat(waited).isAtLeast(SHORT_MILLIS)
    }

    @Test
    fun `a cancelled wait stops as soon as it is woken`() {
        place.take(Taker(leaving = true), 0, never)
        val cancelled = AtomicBoolean(false)
        val canceller = thread {
            Thread.sleep(SHORT_MILLIS)
            cancelled.set(true)
            place.wake()
        }

        val waited = elapsedMillis { assertThat(place.take(Taker(), WAIT_MILLIS, cancelled::get)).isFalse() }
        canceller.join()

        assertThat(waited).isLessThan(WAIT_MILLIS)
    }

    @Test
    fun `a place is given back by its taker only`() {
        val holder = Taker()
        place.take(holder, 0, never)

        assertThat(place.give(Taker())).isFalse()

        assertThat(place.take(Taker(), 0, never)).isFalse()
        assertThat(place.give(holder)).isTrue()
        assertThat(place.take(Taker(), 0, never)).isTrue()
    }

    @Test
    fun `an action for a free place is done only while nobody holds it`() {
        val done = mutableListOf<String>()
        val holder = Taker()

        place.whenFree { done += "libre" }
        place.take(holder, 0, never)
        place.whenFree { done += "tenue" }
        place.give(holder)
        place.whenFree { done += "rendue" }

        assertThat(done).containsExactly("libre", "rendue").inOrder()
    }

    /** Un tenant, qui s'en va ou non. */
    private class Taker(override val leaving: Boolean = false) : AnalysedPlace.Holder

    private companion object {
        const val SHORT_MILLIS = 200L
        const val WAIT_MILLIS = 10_000L
    }
}
