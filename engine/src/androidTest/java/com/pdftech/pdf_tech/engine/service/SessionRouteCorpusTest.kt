package com.pdftech.pdf_tech.engine.service

import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.pages.HiddenRevisions
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test

/**
 * Le corpus sous l'oracle (D-062, B.5, point 8 ; B.5.4.3) : chaque ouverture de l'oracle de Pivoter, un fichier avec un
 * mot de passe ou sans, prend sur cet appareil la voie que dit [Routes] : ce que PdfRenderer reçoit, dans l'ordre, puis
 * la fin de l'ouverture. Les sessions sont servies dans ce processus, où [TestOpener] note ce que reçoit PdfRenderer ;
 * le vrai `:pdf` n'en dirait que la fin ([SessionAnalysisCorpusTest]). Aucune copie ne porte `/Encrypt`.
 */
internal class SessionRouteCorpusTest : SessionHarness() {
    private val device = Device()

    /** Le corpus versionné couvre chaque sorte de voie que permet la version de l'appareil. */
    @Test
    fun eachVersionedOpeningTakesTheExpectedRoute() {
        assertRoutes(CorpusPart.VERSIONED, device.kinds)
    }

    /** Le corpus réel : des originaux, et deux chiffrés au mot de passe utilisateur vide. */
    @Test
    fun eachRealOpeningTakesTheExpectedRoute() {
        CorpusPart.REAL.assumeOnTheDevice()
        assertRoutes(CorpusPart.REAL, setOf(RouteKind.ORIGINAL))
    }

    /**
     * Chaque ouverture de [part] prend sa voie attendue, sauf celles que l'appareil ne joue pas (sous Android 8, un refus
     * de PdfRenderer perdrait ce processus) ; celles qu'il joue couvrent au moins [covered].
     */
    private fun assertRoutes(part: CorpusPart, covered: Set<RouteKind>) {
        val facts = if (part == CorpusPart.REAL) Corpus.realFacts else Corpus.facts
        val expected = PivoterOracle.cases(part).associateWith { case ->
            Routes.expected(case, facts.getValue(case.input), device) { HiddenRevisions.ruleOf(Corpus.file(case.input)) }
        }
        val (played, skipped) = expected.entries.partition { (_, route) -> route.playsOn(device) }
        Log.i(TAG, "${part.name} : ${played.size} jouées, non jouées (B6) : ${skipped.map { it.key.id }}")
        assertThat(played.map { it.value.kind }.toSet()).containsAtLeastElementsIn(covered)

        val wrong = played.mapNotNull { (case, route) ->
            val seen = routeOf(case)
            Log.i(TAG, "${case.id} : $seen (${route.kind})")
            "${case.id} : $seen, attendu ${route.route} (${route.kind})".takeUnless { route.admits(seen) }
        }

        assertWithMessage("${played.size} ouvertures jouées").that(wrong).isEmpty()
    }

    /**
     * La voie que prend l'ouverture de [case], servie dans ce processus, dans le délai de la taille de son fichier (sous
     * Android 8, un chiffré se copie en entier avant de se montrer) ; sa session est libérée avant la suivante.
     */
    private fun routeOf(case: OracleCase): Route {
        val file = Corpus.file(case.input)
        val raster = TestOpener()
        val listener = HeldListener()
        val request = rawRequest(password = case.password?.let(::Password))
        val session = servedInThisProcess(listener, request, opener(file), rulesInThisProcess(raster))
        try {
            runBlocking { withTimeout(timeoutFor(file)) { listener.opened.join() } }
        } finally {
            session.cancel()
            session.close()
            check(waitUntil(TIMEOUT_MILLIS) { session.released }) { "session non libérée : ${case.id}" }
        }
        assertWithMessage("${case.id} : une copie chiffrée").that(raster.given.filter { it.copy && it.encrypted }).isEmpty()
        return Route(raster.given.map { Step(it.copy, it.opened) }, endOf(listener))
    }

    /** La fin dite à [listener] : ouverte, ou ce qui l'en a empêchée. */
    private fun endOf(listener: HeldListener): RouteEnd {
        if (!listener.notOpened.isCompleted) return RouteEnd.Shown(listener.hidesRevisions)
        return when (val end = awaited(listener.notOpened).end) {
            is JobEnd.Refused -> RouteEnd.Refused(end.reasons.toSet())
            else -> RouteEnd.Other("$end")
        }
    }

    private companion object {
        const val TAG = "SessionRoute"
    }
}
