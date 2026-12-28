package com.pdftech.pdf_tech.data.recents

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.files.DocumentRef
import org.junit.jupiter.api.Test
import java.time.Instant

class RecentDocumentTest {
    @Test
    fun `an entry already here wins over the older one, and the latest opened comes first`() {
        val here = recent(1, openedAt = 30, page = 7)
        val older = listOf(recent(1, openedAt = 99, page = 2), recent(2, openedAt = 50))

        val completed = listOf(here).completedBy(older)

        assertThat(completed).containsExactly(recent(2, openedAt = 50), here).inOrder()
    }

    @Test
    fun `the oldest give way, never a favorite`() {
        val favorite = recent(0, openedAt = 0, isFavorite = true)
        val others = (1..MAX_RECENTS).map { recent(it, openedAt = it.toLong()) }

        val completed = emptyList<RecentDocument>().completedBy(others + favorite)

        assertThat(completed).hasSize(MAX_RECENTS)
        assertThat(completed).contains(favorite)
        assertThat(completed).doesNotContain(others.first())
    }

    @Test
    fun `a list full of favorites still shows the document just opened`() {
        val favorites = (1..MAX_RECENTS + 5).map { recent(it, openedAt = it.toLong(), isFavorite = true) }
        val opened = recent(99, openedAt = 1_000)

        val completed = listOf(opened).completedBy(favorites)

        assertThat(completed).containsExactlyElementsIn(favorites + opened)
    }

    @Test
    fun `a moved document keeps its place and its page`() {
        val list = listOf(recent(1, openedAt = 3), recent(2, openedAt = 2, page = 4), recent(3, openedAt = 1))
        val home = DocumentRef.Provider("content://media/7")

        val moved = list.moved(ref(2), home)

        assertThat(moved).containsExactly(list[0], list[1].copy(ref = home), list[2]).inOrder()
    }

    @Test
    fun `a document moved onto another one is there once`() {
        val moved = listOf(recent(1, openedAt = 3), recent(2, openedAt = 2)).moved(ref(2), ref(1))

        assertThat(moved).containsExactly(recent(1, openedAt = 3))
    }

    private fun ref(id: Int) = DocumentRef.Local("/documents/$id.pdf")

    private fun recent(id: Int, openedAt: Long, page: Int = 0, isFavorite: Boolean = false) =
        RecentDocument(ref(id), "$id.pdf", sizeBytes = 10, Instant.ofEpochMilli(openedAt), isFavorite, page)
}
