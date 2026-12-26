package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Limits
import com.pdftech.pdf_tech.engine.document.Modification
import com.pdftech.pdf_tech.engine.document.ModificationKind
import com.pdftech.pdf_tech.engine.document.ToolLimits
import com.pdftech.pdf_tech.engine.pages.Rotate
import org.junit.jupiter.api.Test

/**
 * Le répartiteur réel (R-07, D-060 décision 9) : ce que la garde juge de chaque demande, et les plafonds de son bloc, à
 * la mesure du tas (D-061, E3.5). Aucun document du dépôt n'atteint ceux de la production : ils se mesurent en partie
 * E, et se lisent ici.
 */
class ToolsTest {
    private val request = RotatePages(InputRef(0), WorkspaceRef("w"), Rotation.HALF)

    @Test
    fun `Pivoter is judged as a rotation and held to the ceilings of Pivoter`() {
        val tools = Tools(COMMON_HEAP_MIB * MIB)
        val work = tools.route(request)

        assertThat(work.tool).isInstanceOf(Rotate::class.java)
        assertThat(work.modification).isEqualTo(Modification(setOf(ModificationKind.ROTATE)))
        assertThat(work.limits).isSameInstanceAs(Limits.ROTATE)
        assertThat(tools.sessionLimits.analysis).isSameInstanceAs(Limits.VIEW)
    }

    @Test
    fun `an analysed session has a sixth of the heap, and Pivoter the rest`() {
        for (heapMiB in listOf(96L, 128L, 192L, 230L, 256L, 512L)) {
            val tools = Tools(heapMiB * MIB)
            val share = heapMiB * MIB / 6

            assertCeilings(tools.route(request).limits, Limits.ROTATE.forHeap(heapMiB * MIB - share, Limits.TOOL_HEAP))
            assertCeilings(tools.sessionLimits.input, tools.route(request).limits)
            assertCeilings(tools.sessionLimits.analysis, Limits.VIEW.forHeap(share, Limits.VIEW_HEAP))
        }
    }

    private fun assertCeilings(limits: ToolLimits, expected: ToolLimits) =
        assertThat(limits.heapBound.map { it.ceiling }).isEqualTo(expected.heapBound.map { it.ceiling })

    private companion object {
        const val MIB = 1L shl 20

        /** Le tas de la plupart des téléphones : aucun plafond ne s'y abaisse. */
        const val COMMON_HEAP_MIB = 192L
    }
}
