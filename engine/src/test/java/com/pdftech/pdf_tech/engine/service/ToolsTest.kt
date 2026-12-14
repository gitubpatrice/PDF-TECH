package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Limits
import com.pdftech.pdf_tech.engine.document.Modification
import com.pdftech.pdf_tech.engine.document.ModificationKind
import com.pdftech.pdf_tech.engine.pages.Rotate
import org.junit.jupiter.api.Test

/**
 * Le répartiteur réel (R-07, D-060 décision 9) : ce que la garde juge de chaque demande, et les plafonds de son bloc.
 * Aucun document du dépôt n'atteint ceux de la production : ils se mesurent en partie E, et se lisent ici.
 */
class ToolsTest {
    @Test
    fun `Pivoter is judged as a rotation and held to the ceilings of Pivoter`() {
        val work = Tools.route(RotatePages(InputRef(0), WorkspaceRef("w"), Rotation.HALF))

        assertThat(work.tool).isInstanceOf(Rotate::class.java)
        assertThat(work.modification).isEqualTo(Modification(setOf(ModificationKind.ROTATE)))
        assertThat(work.limits).isSameInstanceAs(Limits.ROTATE)
    }
}
