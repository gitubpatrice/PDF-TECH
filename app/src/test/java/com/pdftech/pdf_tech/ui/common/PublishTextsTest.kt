package com.pdftech.pdf_tech.ui.common

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.PublishProblem
import com.pdftech.pdf_tech.data.outputs.PublishResult.NotPublished
import org.junit.jupiter.api.Test

/** Ce que dit une publication manquée : un document pas remis n'est pas un fichier pas retiré (D-063, E8). */
class PublishTextsTest {
    @Test
    fun `rien ne reste, rien de plus à dire`() {
        assertThat(NotPublished(PublishProblem.NoRoom, left = emptyList()).texts(R.string.not_saved))
            .containsExactly(uiText(R.string.not_saved), uiText(R.string.failure_storage_full)).inOrder()
    }

    @Test
    fun `ce qui reste est nommé`() {
        assertThat(NotPublished(PublishProblem.NoRoom, left = listOf("a.pdf", "b.pdf")).texts(R.string.not_saved).last())
            .isEqualTo(uiText(R.string.not_saved_left, "a.pdf, b.pdf"))
    }

    @Test
    fun `un document pas remis dit où est son contenu`() {
        assertThat(NotPublished(PublishProblem.NoRoom, left = listOf("a.pdf"), unrestored = true).texts(R.string.not_saved).last())
            .isEqualTo(uiText(R.string.not_saved_unrestored, "a.pdf"))
    }

    /** « Pas enregistré » au-dessus de « Document enregistré » : l'écran se contredirait. */
    @Test
    fun `un premier fichier enregistré n'est pas dit perdu`() {
        val problem = NotPublished(PublishProblem.NoRoom, left = emptyList())
        val saved = Saved(files = emptyList(), Destination.AppFolder())

        assertThat(ToolState.Finished("a.pdf", saved = null, problem).problemTexts().first()).isEqualTo(uiText(R.string.not_saved))
        assertThat(ToolState.Finished("a.pdf", saved, problem).problemTexts().first()).isEqualTo(uiText(R.string.not_saved_elsewhere))
        assertThat(ToolState.Finished("a.pdf", saved, problem = null).problemTexts()).isEmpty()
    }

    @Test
    fun `quitter un enregistrement ne promet pas qu'il n'aboutira pas`() {
        for (state in listOf(ToolState.Checking, ToolState.Running(null))) assertThat(state.leavingText).isEqualTo(R.string.leave_text)
        for (state in listOf(ToolState.Publishing, ToolState.Cancelling)) {
            assertThat(state.leavingText).isEqualTo(R.string.leave_text_saving)
        }
    }
}
