package com.pdftech.pdf_tech.engine.client

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.RenderOnlyReason
import org.junit.jupiter.api.Test

/**
 * La raison d'une session ouverte pour le rendu seul sur le fil (D-062, B.4, point 9) : `ISessionListener.renderOnly`
 * la passe par son rang. Les tests de `SessionAnalysisTest` l'éprouvent d'un processus à l'autre.
 */
class SessionWireTest {
    @Test
    fun `each reason comes back from the wire as it left`() {
        val back = RenderOnlyReason.entries.map { renderOnlyReasonOf(it.wire) }

        assertThat(back).containsExactlyElementsIn(RenderOnlyReason.entries).inOrder()
    }

    @Test
    fun `an unknown rank is read as an error of the engine`() {
        val unknown = listOf(-1, RenderOnlyReason.entries.size, Int.MAX_VALUE).map(::renderOnlyReasonOf)

        assertThat(unknown).containsExactly(RenderOnlyReason.INTERNAL, RenderOnlyReason.INTERNAL, RenderOnlyReason.INTERNAL)
    }
}
