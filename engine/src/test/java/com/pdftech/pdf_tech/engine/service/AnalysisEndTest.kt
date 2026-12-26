package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.RenderOnlyReason
import org.junit.jupiter.api.Test

/**
 * L'issue d'une analyse de session que son attrape-tout fait finir avant son terme (D-062, B.4, point 10 ;
 * [analysisEndOf]). Les tests de `SessionAnalysisTest` éprouvent les autres issues d'un processus à l'autre.
 */
class AnalysisEndTest {
    @Test
    fun `a cancelled analysis says nothing`() {
        assertThat(analysisEndOf(JobEnd.Cancelled)).isEqualTo(AnalysisEnd.Cancelled)
    }

    @Test
    fun `an exhausted heap exhausts the process, without an outcome`() {
        assertThat(analysisEndOf(JobEnd.Failed(Failure.OutOfMemory))).isEqualTo(AnalysisEnd.Exhausted)
    }

    @Test
    fun `a file that overflows the stack leaves the document unreadable`() {
        assertThat(analysisEndOf(JobEnd.Refused(listOf(Refusal.Unreadable)))).isEqualTo(UNREADABLE)
    }

    /** Une cause hors du document : la session reste pour le rendu (D-062, « Précisions de C », C.1, point 1). */
    @Test
    fun `a full disk leaves the session for rendering only, for want of space`() {
        assertThat(analysisEndOf(JobEnd.Failed(Failure.StorageFull)))
            .isEqualTo(AnalysisEnd.RenderOnly(RenderOnlyReason.NO_SPACE))
    }

    @Test
    fun `any other failure is an error of the engine, never a refusal of the document`() {
        val ends = listOf(
            JobEnd.Failed(Failure.Internal),
            JobEnd.Failed(Failure.EngineStopped),
            JobEnd.Failed(Failure.InputUnavailable(InputRef(0), InputProblem.ACCESS_LOST)),
        )

        assertThat(ends.map(::analysisEndOf)).containsExactly(INTERNAL, INTERNAL, INTERNAL)
    }

    private companion object {
        val UNREADABLE = AnalysisEnd.RenderOnly(RenderOnlyReason.UNREADABLE)
        val INTERNAL = AnalysisEnd.RenderOnly(RenderOnlyReason.INTERNAL)
    }
}
