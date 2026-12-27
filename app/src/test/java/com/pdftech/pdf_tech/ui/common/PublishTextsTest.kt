package com.pdftech.pdf_tech.ui.common

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.outputs.PublishProblem
import com.pdftech.pdf_tech.data.outputs.PublishResult.NotPublished
import org.junit.jupiter.api.Test

/** Ce que dit une publication manquée : un document pas remis n'est pas un fichier pas retiré (D-063, E8). */
class PublishTextsTest {
    @Test
    fun `rien ne reste, rien de plus à dire`() {
        assertThat(NotPublished(PublishProblem.NoRoom, left = emptyList()).texts())
            .containsExactly(uiText(R.string.not_saved), uiText(R.string.failure_storage_full)).inOrder()
    }

    @Test
    fun `ce qui reste est nommé`() {
        assertThat(NotPublished(PublishProblem.NoRoom, left = listOf("a.pdf", "b.pdf")).texts().last())
            .isEqualTo(uiText(R.string.not_saved_left, "a.pdf, b.pdf"))
    }

    @Test
    fun `un document pas remis dit où est son contenu`() {
        assertThat(NotPublished(PublishProblem.NoRoom, left = listOf("a.pdf"), unrestored = true).texts().last())
            .isEqualTo(uiText(R.string.not_saved_unrestored, "a.pdf"))
    }
}
