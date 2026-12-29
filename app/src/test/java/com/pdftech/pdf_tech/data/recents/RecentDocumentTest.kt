package com.pdftech.pdf_tech.data.recents

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.files.DocumentInfo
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
        val favorites = listOf(recent(0, openedAt = 0, isFavorite = true), recent(99, openedAt = 1_000, isFavorite = true))
        val others = (1..MAX_RECENTS + 1).map { recent(it, openedAt = it.toLong()) }

        val completed = emptyList<RecentDocument>().completedBy(others + favorites)

        assertThat(completed).containsExactlyElementsIn(others.drop(1) + favorites)
    }

    @Test
    fun `a document opened again comes first, with its star, its page and what is still known of it`() {
        val list = listOf(recent(1, openedAt = 3), recent(2, openedAt = 2, page = 4, isFavorite = true))

        val opened = list.opened(ref(2), DocumentInfo(name = null, size = 20), Instant.ofEpochMilli(9))

        assertThat(opened)
            .containsExactly(list[1].copy(info = DocumentInfo("2.pdf", 20), openedAt = Instant.ofEpochMilli(9)), list[0]).inOrder()
    }

    @Test
    fun `one more favorite than allowed is refused, the others may still change`() {
        val favorites = (1..MAX_FAVORITES).map { recent(it, openedAt = it.toLong(), isFavorite = true) }
        val list = favorites + recent(99, openedAt = 0)

        assertThat(list.favored(ref(99), isFavorite = true)).isNull()
        assertThat(list.favored(ref(1), isFavorite = true)).isEqualTo(list)
        val freed = checkNotNull(list.favored(ref(1), isFavorite = false))
        assertThat(freed.favored(ref(99), isFavorite = true)?.last()?.isFavorite).isTrue()
    }

    /** Sans son étoile, il n'est plus qu'un récent comme les autres, à sa date. */
    @Test
    fun `an old favorite that loses its star leaves a full list`() {
        val old = recent(0, openedAt = 0, isFavorite = true)
        val recents = (MAX_RECENTS downTo 1).map { recent(it, openedAt = it.toLong()) }

        assertThat((recents + old).favored(old.ref, isFavorite = false)).isEqualTo(recents)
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
        RecentDocument(ref(id), DocumentInfo("$id.pdf", size = 10), Instant.ofEpochMilli(openedAt), isFavorite, page)
}
