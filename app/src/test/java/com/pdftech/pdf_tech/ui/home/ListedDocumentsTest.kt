package com.pdftech.pdf_tech.ui.home

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.DocumentState
import com.pdftech.pdf_tech.data.recents.ListedDocument
import com.pdftech.pdf_tech.data.recents.RecentDocument
import org.junit.jupiter.api.Test
import java.time.Instant

class ListedDocumentsTest {
    /** Proposer à sa place le document d'avant tromperait : « Reprendre » est celui qu'on quittait, ou rien. */
    @Test
    fun `only the last document is resumed, and only if it opens`() {
        val before = listed("avant.pdf", DocumentState.Available)
        val last = listed("dernier.pdf", DocumentState.Available)

        assertThat(listOf(last, before).toResume()).isEqualTo(last)
        for (state in listOf(DocumentState.Missing, DocumentState.AccessLost, null)) {
            assertThat(listOf(last.copy(state = state), before).toResume()).isNull()
        }
        assertThat(emptyList<ListedDocument>().toResume()).isNull()
    }

    @Test
    fun `a search keeps the names that hold it, and nothing searched keeps them all`() {
        val list = listOf(listed("Relevé.pdf"), listed("Contrat.pdf"), listed(name = null))

        assertThat(list.named("releve")).containsExactly(list[0])
        assertThat(list.named(" ")).isEqualTo(list)
    }

    private fun listed(name: String?, state: DocumentState? = null) =
        ListedDocument(RecentDocument(DocumentRef.Local("/$name"), DocumentInfo(name, size = 1), Instant.EPOCH), state)
}
