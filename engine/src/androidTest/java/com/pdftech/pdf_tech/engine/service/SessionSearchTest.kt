package com.pdftech.pdf_tech.engine.service

import android.os.Process
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.Frontier
import com.pdftech.pdf_tech.engine.client.ISession
import com.pdftech.pdf_tech.engine.client.ISessionTaskListener
import com.pdftech.pdf_tech.engine.client.SessionCalls
import com.pdftech.pdf_tech.engine.client.SessionDemand
import com.pdftech.pdf_tech.engine.client.SessionPart
import com.pdftech.pdf_tech.engine.client.SessionTaskEnd
import com.pdftech.pdf_tech.engine.client.SessionTaskRequest
import com.pdftech.pdf_tech.engine.client.TaskEnd
import com.pdftech.pdf_tech.engine.client.TaskPart
import com.pdftech.pdf_tech.engine.contract.PageText
import com.pdftech.pdf_tech.engine.contract.SearchEvent
import com.pdftech.pdf_tech.engine.contract.SearchEvent.PageSearched
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.document.ContentPdf
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

/**
 * Une recherche à travers la frontière (D-062, D.3) : `:probe` lit et compare, ce processus reçoit, page après page. Ce
 * qu'elle trouve dans une page, et où, se prouve dans `FoldedPageTest` et sur le corpus.
 */
internal class SessionSearchTest : SessionHarness() {

    /** De la page demandée à la dernière, puis de la première : chaque page se dit, même sans occurrence. */
    @Test
    fun aSearchSaysEveryPageFromTheOneAsked() {
        val session = open(pdf("un chat", "rien", "deux chats, un CHAT", "Chat"))

        val events = search(session, "chat", from = 2)

        val pages = events.filterIsInstance<PageSearched>()
        assertThat(pages.map { it.page to it.matches.size }).containsExactly(2 to 2, 3 to 1, 0 to 1, 1 to 0).inOrder()
        assertThat(pages.all { it.isComplete }).isTrue()
        assertThat(events.last()).isEqualTo(SearchEvent.Finished(isTruncated = false))
        assertThat(events).hasSize(pages.size + 1)
    }

    /** Plus d'occurrences qu'un morceau n'en tient : la page se dit une fois, toutes ses occurrences ensemble. */
    @Test
    fun aPageOfManyOccurrencesIsSaidOnce() {
        val session = open(pdf("e".repeat(MANY), "e"))

        val pages = search(session, "e").filterIsInstance<PageSearched>()

        assertThat(pages.map { it.matches.size }).containsExactly(MANY, 1).inOrder()
        assertThat(pages.first().matches.map { it.quads.single().lowerLeft.x }).isInStrictOrder()
    }

    /** Un formulaire que PdfBox ne lit pas : rien trouvé, mais la page ne prouve pas l'absence. */
    @Test
    fun aPageNotReadInFullIsSaid() {
        val document = ContentPdf.document("/F0 Do", ContentPdf.text("lu"), more = "/Type /Page")
            .put(ContentPdf.FORM, ContentPdf.form(ContentPdf.text("perdu"), more = "/Filter /Inconnu"))

        val pages = search(open(written(document)), "perdu").filterIsInstance<PageSearched>()

        assertThat(pages.map(PageSearched::isComplete)).containsExactly(false, true).inOrder()
    }

    /** Autant d'occurrences que la borne, et pas une de plus : tout a été cherché, et rien ne dit le contraire. */
    @Test
    fun aSearchThatEndsAtItsBoundIsWhole() {
        val pages = SearchWork.MAX_MATCHES / MANY
        val last = "e".repeat(SearchWork.MAX_MATCHES - pages * MANY)

        val events = search(open(pdf(*Array(pages) { "e".repeat(MANY) }, last, "rin")), "e")

        assertThat(events.filterIsInstance<PageSearched>().sumOf { it.matches.size }).isEqualTo(SearchWork.MAX_MATCHES)
        assertThat(events.last()).isEqualTo(SearchEvent.Finished(isTruncated = false))
    }

    /** À sa borne d'occurrences, la recherche s'arrête, sans lire la suite, et le dit. */
    @Test
    fun aSearchStopsAtItsBoundAndSaysIt() {
        val pages = SearchWork.MAX_MATCHES / MANY + 1
        val session = open(pdf(*Array(pages + 1) { "e".repeat(MANY) }))

        val events = search(session, "e")

        assertThat(events.filterIsInstance<PageSearched>()).hasSize(pages)
        assertThat(events.filterIsInstance<PageSearched>().sumOf { it.matches.size }).isEqualTo(SearchWork.MAX_MATCHES)
        assertThat(events.last()).isEqualTo(SearchEvent.Finished(isTruncated = true))
    }

    @Test
    fun aSearchForNothingVisibleReadsNothing() {
        assertThat(search(open(pdf("un chat")), " \u00AD")).containsExactly(SearchEvent.Finished(isTruncated = false))
    }

    @Test
    fun aSessionThatOnlyRendersHasNoSearch() {
        assertThat(search(open(analysis = false), "chat")).containsExactly(SearchEvent.Unavailable)
    }

    @Test
    fun aSearchOutOfItsBoundsIsAnErrorOfTheCaller() {
        val session = open(pdf("un chat"))

        assertThrows(IllegalArgumentException::class.java) { session.search("chat", from = 1) }
        assertThrows(IllegalArgumentException::class.java) { session.search("a".repeat(Session.MAX_QUERY + 1), from = 0) }
        search(session, "a".repeat(Session.MAX_QUERY))
    }

    /**
     * La recherche dont on ne veut que la première page s'annule : abandonnée en suspens, sans annulation, elle ferait arrêter
     * `:probe` par le chien de garde, et la suivante ne serait pas servie.
     */
    @Test
    fun aSearchDroppedLeavesTheNext() {
        val session = open(pdf(*Array(PAGES) { "un chat" }))
        val probe = pidOf(PROBE)

        runBlocking { withTimeout(TIMEOUT_MILLIS) { session.search("chat", 0).first() } }

        assertThat(waitUntil(2 * GRACE_MILLIS) { pidOf(PROBE) != probe }).isFalse()
        assertThat(search(session, "chat")).hasSize(PAGES + 1)
    }

    /** La fin d'une recherche dite, la suivante peut partir, même de là où cette fin s'apprend. */
    @Test
    fun aSearchCanStartFromTheEndOfAnother() {
        val session = open(pdf("un chat"))
        val seconds = mutableListOf<SearchEvent>()

        runBlocking {
            withTimeout(TIMEOUT_MILLIS) {
                session.search("un", 0).collect { event ->
                    if (event is SearchEvent.Finished) seconds += session.search("chat", 0).toList()
                }
            }
        }

        assertThat(seconds.last()).isEqualTo(SearchEvent.Finished(isTruncated = false))
    }

    @Test
    fun aSearchEndsWhenTheEngineDies() {
        val session = open(pdf(*Array(PAGES) { "un chat" }))
        val events = mutableListOf<SearchEvent>()

        runBlocking {
            withTimeout(TIMEOUT_MILLIS) {
                session.search("chat", 0).collect { event ->
                    if (events.isEmpty()) Process.killProcess(checkNotNull(pidOf(PROBE)))
                    events += event
                }
            }
        }

        assertThat(events.last()).isEqualTo(SearchEvent.Unavailable)
        assertThat(events.filterIsInstance<PageSearched>().size).isLessThan(PAGES)
    }

    /** Un texte demandé au milieu d'une recherche n'en attend pas la fin. */
    @Test
    fun aTextIsServedDuringASearch() {
        val session = open(pdf(*Array(PAGES) { "un chat" }))
        val texts = mutableListOf<PageText>()

        runBlocking {
            withTimeout(TIMEOUT_MILLIS) {
                session.search("chat", 0).collect { event -> if (event is PageSearched) texts += session.text(event.page) }
            }
        }

        assertThat(texts).hasSize(PAGES)
        assertThat(texts.map { text -> (text as PageText.Read).words.map { it.text } }.distinct())
            .containsExactly(listOf("un", "chat"))
    }

    /** L'accusé part une fois le morceau employé : c'est ce qui retient `:pdf` quand l'écran ne suit pas. */
    @Test
    fun aPartIsAcknowledgedOnceUsed() = withLink { link ->
        val calls = mutableListOf<String>()
        val remote = object : ISession by EMPTY {
            override fun start(request: SessionTaskRequest, listener: ISessionTaskListener) {
                repeat(2) { listener.partial(TaskPart(SessionPart.Words(emptyList()))) }
                listener.finished(TaskEnd(SessionTaskEnd.TextRead(isComplete = true)))
            }

            override fun acknowledge(id: Long) {
                calls += "accusé"
            }
        }

        runBlocking {
            SessionCalls(Dispatchers.IO, this, Frontier.RENDER_MILLIS, GRACE_MILLIS)
                .task(link, remote, SessionDemand.Text(0)) { calls += "employé" }
        }

        assertThat(calls).containsExactly("employé", "accusé", "employé", "accusé").inOrder()
    }

    private fun open(file: File): Session = open(file, analysis = true)

    private fun search(session: Session, query: String, from: Int = 0): List<SearchEvent> =
        runBlocking { withTimeout(TIMEOUT_MILLIS) { session.search(query, from).toList() } }

    /** Un document dont chaque page porte l'un de [texts]. */
    private fun pdf(vararg texts: String): File =
        written(ContentPdf.document(*texts.map { ContentPdf.text(it) }.toTypedArray(), more = "/Type /Page"))

    private fun written(pdf: HandWrittenPdf): File = pdf.write(File(directoryOf(newWorkspace()), "cherche.pdf"))

    private companion object {
        /** Les occurrences d'une page : plus de quatre morceaux de 32 Kio. */
        const val MANY = 3_000

        /** Plus de pages que de morceaux en vol. */
        const val PAGES = 8
    }
}
