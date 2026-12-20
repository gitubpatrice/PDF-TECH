package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import android.system.Os
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.RenderResult
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf.Table
import com.pdftech.pdf_tech.engine.document.TooLargeException
import com.pdftech.pdf_tech.engine.pages.HiddenRevisions
import com.pdftech.pdf_tech.engine.pages.MarkedPage
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpening
import com.pdftech.pdf_tech.engine.write.Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * La copie réécrite, vue d'une session servie dans ce processus (D-062, B.5.3, point 9) : ce qu'elle montre, et comme
 * elle le montre (le jumeau en clair de chaque chiffré) ; par où passe PdfRenderer, que [TestOpener] note : la copie de
 * secours à partir d'Android 9, celle de précaution sous Android 8, où PdfRenderer ne reçoit jamais `/Encrypt` ; ses
 * replis ; la voie tenue de la sonde à la fin de l'ouverture ; son annulation ; ses descripteurs. Servie ici pour lire
 * ce que reçoit PdfRenderer et la voie de ce processus. Les fins de la copie elle-même sont dans [RewrittenCopyTest].
 *
 * Aucun test d'ici ne fait refuser un fichier par le vrai PdfRenderer d'Android 8, qui se perdrait pour ce processus
 * (B6) : là, [TestOpener] refuse lui-même.
 */
internal class SessionCopyTest : SessionHarness() {
    private val folder = directoryOf(newWorkspace())
    private val served = CopyOnWriteArrayList<ServedSession>()

    /** Ce qu'un test qui a échoué laisse ouvert se libère : les deux places de ce processus sont libres pour le suivant. */
    @After
    fun releaseAll() {
        served.forEach { session ->
            session.cancel()
            session.close()
        }
        check(waitUntil(TIMEOUT_MILLIS) { served.all(ServedSession::released) }) { "session non libérée" }
    }

    /**
     * Un chiffré que PdfBox ouvre sans mot de passe et que PDFium refuse (`/Perms` qui ne tient pas, B.5.3.2) se montre
     * par la copie, comme son jumeau en clair : à partir d'Android 9, PdfRenderer a refusé l'original, puis reçu la
     * copie de secours ; sous Android 8, la copie de précaution seule, jamais l'original. La copie ne porte pas
     * `/Encrypt`, seul PdfRenderer la tient, et rien d'elle ne reste après la libération.
     */
    @Test
    fun whatPdfBoxOpensAndPdfRendererRefusesIsShownByTheCopy() {
        for (name in listOf(P_REWRITTEN, PERMS_WITHOUT_ADB)) {
            val raster = TestOpener()
            val session = opening(Corpus.file(name), password = null, rulesInThisProcess(raster))

            assertRendersAs(session, Corpus.twinOf(name), name)
            assertWithMessage(name).that(session.listener.hidesRevisions).isFalse()
            val route = raster.given.map { it.copy to it.opened }
            if (PdfRendererOpener.refusalSpoils) {
                assertWithMessage(name).that(route).containsExactly(true to true)
            } else {
                assertWithMessage(name).that(route).containsExactly(false to false, true to true).inOrder()
            }
            assertWithMessage(name).that(raster.given.single { it.copy }.encrypted).isFalse()
            assertWithMessage(name).that(descriptorsOnCopies()).isAtLeast(1)

            released(session)
            assertWithMessage(name).that(descriptorsOnCopies()).isEqualTo(0)
        }
    }

    /**
     * Chaque chiffré sain du corpus, ouvert avec un mot de passe qui l'ouvre, se montre ; montré par la copie, chacune
     * de ses pages se rend comme celle de son jumeau en clair (l'oracle de pikepdf, D-062, B.5.3, point 9). Sous
     * Android 8, tous par la copie, et PdfRenderer ne reçoit jamais `/Encrypt` : il n'est pas perdu, une autre session
     * rend encore. Ailleurs, la copie montre au moins ceux que PdfRenderer ne lit pas.
     */
    @Test
    fun everySoundEncryptedFileIsShownAsItsTwinInClear() {
        var copies = 0
        for ((name, encryption) in Corpus.standardEncrypted) {
            val raster = TestOpener()
            val session = opening(Corpus.file(name), openingPassword(encryption), rulesInThisProcess(raster))
            awaited(session.listener.opened)

            val byTheCopy = raster.given.last().copy
            if (byTheCopy) {
                copies++
                assertRendersAs(session, Corpus.twinOf(name), name)
            }
            if (PdfRendererOpener.refusalSpoils) {
                assertWithMessage(name).that(byTheCopy).isTrue()
                assertWithMessage(name).that(raster.given.none { it.encrypted }).isTrue()
            }
            released(session)
        }

        assertThat(copies).isGreaterThan(0)
        val witness = opening(document, password = null, rulesInThisProcess())
        assertRendersAs(witness, document, PLAIN)
        released(witness)
    }

    /**
     * Un chiffré qui exige son mot de passe, ouvert avec lui : à partir d'Android 15, PdfRenderer ouvre l'original avec
     * ce mot de passe (`LoadParams`, B.5, point 7), sans copie ; avant, il n'en prend pas, et seule la copie le montre.
     * L'image ne les distingue pas, la copie de secours rattrapant un original refusé : le chemin, si.
     */
    @Test
    fun aFileThatNeedsItsPasswordIsShownByTheOriginalWherePdfRendererTakesOne() {
        for (name in listOf(ENCRYPTED, EMPTY_OWNER)) {
            for (password in passwordsOf(name).toList().filter { it.text.isNotEmpty() }) {
                val raster = TestOpener()
                val session = opening(Corpus.file(name), password, rulesInThisProcess(raster))
                awaited(session.listener.opened)

                val route = raster.given.map { it.copy to it.opened }
                assertWithMessage("$name, ${password.text}").that(route).containsExactly(!PdfRendererOpener.takesPassword to true)
                released(session)
            }
        }
    }

    /**
     * Une copie qui ne se fait pas laisse place à l'original, là où il y en a un : un chiffré trop grand pour la copie
     * (plafonds resserrés) ou que PdfBox refuse, sous Android 8 ; un fichier dont PdfRenderer cacherait une révision,
     * qui le dit alors (Android 11 à 15). Ailleurs, l'original directement.
     */
    @Test
    fun aCopyNotMadeFallsBackToTheOriginalWhereThereIsOne() {
        val owner = Corpus.file(OWNER_ONLY)
        val hidden = hiddenRevision()
        val cases = listOf(
            Triple(owner, tightened(encryptedInputBytes = 1), PdfBoxOpener(DocumentOpener::open)),
            Triple(owner, tightened(), refusingCopies),
            Triple(hidden, tightened(), refusingCopies),
        )
        for ((file, limits, pdfBox) in cases) {
            val raster = TestOpener()
            val session = opening(file, password = null, rulesInThisProcess(raster, limits, pdfBox = pdfBox))
            awaited(session.listener.opened)

            assertWithMessage(file.name).that(raster.given.map { it.copy to it.opened }).containsExactly(false to true)
            val hides = file == hidden && HiddenRevisions.onThisDevice
            assertWithMessage(file.name).that(session.listener.hidesRevisions).isEqualTo(hides)
            released(session)
        }
    }

    /**
     * Une copie qui ne se fait pas, sans original pour la remplacer, refuse la session pour ce qui l'a empêchée : un
     * chiffré qui exige son mot de passe, avant Android 15, sans passer par PdfRenderer ; une copie de secours, après
     * le refus de PdfRenderer, dont la fin est plus juste que le sien (à partir d'Android 9 : sous Android 8, la copie
     * de précaution a un repli).
     */
    @Test
    fun aCopyNotMadeWithoutAFallbackRefusesTheSessionForWhatStoppedIt() {
        val (user, _) = passwordsOf(ENCRYPTED)
        val raster = TestOpener()
        val session = opening(Corpus.file(ENCRYPTED), user, rulesInThisProcess(raster, pdfBox = refusingCopies))
        if (PdfRendererOpener.takesPassword) {
            awaited(session.listener.opened)
            released(session)
        } else {
            assertThat(awaited(session.listener.notOpened).end).isEqualTo(JobEnd.Refused(listOf(TOO_LARGE)))
            assertThat(raster.given).isEmpty()
        }

        if (!PdfRendererOpener.refusalSpoils) {
            val rescued = TestOpener()
            val refused = opening(Corpus.file(P_REWRITTEN), password = null, rulesInThisProcess(rescued, pdfBox = refusingCopies))
            assertThat(awaited(refused.listener.notOpened).end).isEqualTo(JobEnd.Refused(listOf(TOO_LARGE)))
            assertThat(rescued.given.map { it.copy to it.opened }).containsExactly(false to false)
        }
    }

    /**
     * Une copie que PdfRenderer refuse sans se perdre laisse place à l'original, là où il y en a un : celui d'un chiffré
     * « propriétaire seul » après sa copie de précaution ; celui d'une révision cachée, qui le dit alors (Android 11 à
     * 15). Sans original pour la remplacer, la session est illisible : avant Android 15, un chiffré qui exige son mot
     * de passe. [TestOpener] refuse lui-même les copies, sans PdfRenderer.
     */
    @Test
    fun aCopyThatPdfRendererRefusesFallsBackToTheOriginalOrIsUnreadable() {
        val precaution = TestOpener(copies = RasterOpening.Unreadable, spoilsOnRefusal = true, losesOnRefusal = false)
        val owner = opening(Corpus.file(OWNER_ONLY), password = null, rulesInThisProcess(precaution))
        awaited(owner.listener.opened)
        assertThat(precaution.given.map { it.copy to it.opened }).containsExactly(true to false, false to true).inOrder()
        released(owner)

        val refusing = TestOpener(copies = RasterOpening.Unreadable, spoilsOnRefusal = false)
        val hidden = opening(hiddenRevision(), password = null, rulesInThisProcess(refusing))
        awaited(hidden.listener.opened)
        val route = if (HiddenRevisions.onThisDevice) listOf(true to false, false to true) else listOf(false to true)
        assertThat(refusing.given.map { it.copy to it.opened }).containsExactlyElementsIn(route).inOrder()
        assertThat(hidden.listener.hidesRevisions).isEqualTo(HiddenRevisions.onThisDevice)
        released(hidden)

        if (!PdfRendererOpener.takesPassword) {
            val (user, _) = passwordsOf(ENCRYPTED)
            val alone = TestOpener(copies = RasterOpening.Unreadable, spoilsOnRefusal = false)
            val result = awaited(opening(Corpus.file(ENCRYPTED), user, rulesInThisProcess(alone)).listener.notOpened)
            assertThat(result.end).isEqualTo(UNREADABLE)
            assertThat(result.spoilsRenderer).isFalse()
            assertThat(alone.given.map { it.copy to it.opened }).containsExactly(true to false)
        }
    }

    /**
     * Un PdfRenderer qu'un refus a perdu ne reçoit plus rien de l'ouverture (B6), et la session dit le refus et la
     * perte : la copie de précaution refusée, sans l'original pour repli, comme sous Android 8 ; l'original refusé, sans
     * la copie de secours, perdu sans que le choix l'ait prévu. Perdu par une autre session avant la copie, la copie n'y
     * peut rien : `EngineStopped`.
     */
    @Test
    fun nothingMoreGoesToAPdfRendererThatARefusalLost() {
        val byTheCopy = TestOpener(copies = RasterOpening.Unreadable, spoilsOnRefusal = true)
        val byTheOriginal = TestOpener(originals = RasterOpening.Unreadable, spoilsOnRefusal = false, losesOnRefusal = true)
        for ((raster, given) in listOf(byTheCopy to (true to false), byTheOriginal to (false to false))) {
            val result = awaited(opening(Corpus.file(OWNER_ONLY), password = null, rulesInThisProcess(raster)).listener.notOpened)

            assertWithMessage("$given").that(result.end).isEqualTo(UNREADABLE)
            assertWithMessage("$given").that(result.spoilsRenderer).isTrue()
            assertWithMessage("$given").that(raster.given.map { it.copy to it.opened }).containsExactly(given)
        }

        val before = TestOpener(copies = RasterOpening.Lost, spoilsOnRefusal = true)
        val result = awaited(opening(Corpus.file(OWNER_ONLY), password = null, rulesInThisProcess(before)).listener.notOpened)
        assertThat(result.end).isEqualTo(LOST)
        assertThat(result.spoilsRenderer).isFalse()
        assertThat(before.given.map { it.copy to it.opened }).containsExactly(true to false)
    }

    /**
     * La voie « outil » reste à l'ouverture de sa sonde à sa fin (point 3), éprouvé par barrières : la sonde arrêtée,
     * une tâche d'outil se met en file ; la sonde finie, PdfRenderer refuse l'original, lentement (une voie rendue
     * laisserait la tâche d'outil commencer), et la copie de secours entre alors que la tâche d'outil n'a pas commencé.
     * PdfRenderer répond lentement sur la copie aussi : la tâche d'outil ne commence qu'après sa réponse.
     */
    @Test
    fun theLaneStaysHeldFromTheProbeToTheEndOfTheOpening() {
        val probe = Gate()
        val copy = Gate()
        val tool = CountDownLatch(1)
        val copyShownFirst = AtomicBoolean(false)
        val slowly = { Thread.sleep(MARGIN_MILLIS) }
        val raster = TestOpener(RasterOpening.Encrypted, spoilsOnRefusal = false, beforeOriginal = slowly, beforeCopy = slowly)
        val rules = rulesInThisProcess(raster, pdfBox = copy.opener(), prober = probe.prober())
        val session = opening(Corpus.file(OWNER_ONLY), password = null, rules)
        assertThat(probe.reached()).isTrue()
        EngineRuntime.toolThread.execute {
            copyShownFirst.set(raster.given.any { it.copy })
            tool.countDown()
        }

        probe.open()
        assertThat(copy.reached()).isTrue()
        assertThat(tool.count).isEqualTo(1L)

        copy.open()
        awaited(session.listener.opened)
        assertThat(tool.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)).isTrue()
        assertThat(copyShownFirst.get()).isTrue()
        released(session)
    }

    /**
     * Une ouverture annulée pendant que sa sonde tourne rend la voie (point 3), éprouvé par barrières : la sonde
     * arrêtée, la voie est tenue, et une tâche d'outil se met en file ; l'ouverture annulée, puis la sonde libérée, elle
     * finit annulée, et la tâche d'outil commence. Annulée en file, une tâche de l'ouverture finit sans tourner, et la
     * voie est rendue de même ([aQueuedCopyEndsUnrunWhenItsOpeningIsCancelled]).
     */
    @Test
    fun anOpeningCancelledWhileItsProbeRunsGivesTheLaneBack() {
        val probe = Gate()
        val next = CountDownLatch(1)
        val session = opening(Corpus.file(OWNER_ONLY), password = null, rulesInThisProcess(prober = probe.prober()))
        assertThat(probe.reached()).isTrue()
        EngineRuntime.toolThread.execute { next.countDown() }

        session.session.cancel()
        probe.open()

        assertThat(awaited(session.listener.notOpened).end).isEqualTo(JobEnd.Cancelled)
        assertThat(next.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)).isTrue()
    }

    /**
     * Une copie en file derrière la sonde d'une autre session, qui tourne, finit sans tourner si son ouverture s'annule
     * (point 9) ; l'autre session s'ouvre ensuite, et la voie est rendue par les deux.
     */
    @Test
    fun aQueuedCopyEndsUnrunWhenItsOpeningIsCancelled() {
        val original = Gate()
        val copies = AtomicInteger()
        val counting = PdfBoxOpener { channel, password, memory, checkpoint ->
            copies.incrementAndGet()
            DocumentOpener.open(channel, password, memory, checkpoint)
        }
        val raster = TestOpener(originals = RasterOpening.Encrypted, spoilsOnRefusal = false, beforeOriginal = original::pass)
        val cancelled = opening(Corpus.file(OWNER_ONLY), password = null, rulesInThisProcess(raster, pdfBox = counting))
        assertThat(original.reached()).isTrue()
        val probe = Gate()
        val other = opening(Corpus.file(OWNER_ONLY), password = null, rulesInThisProcess(prober = probe.prober()))
        assertThat(probe.reached()).isTrue()

        original.open()
        Thread.sleep(MARGIN_MILLIS)
        cancelled.session.cancel()

        assertThat(awaited(cancelled.listener.notOpened).end).isEqualTo(JobEnd.Cancelled)
        assertThat(copies.get()).isEqualTo(0)
        probe.open()
        awaited(other.listener.opened)
        released(other)
        val tool = CountDownLatch(1)
        EngineRuntime.toolThread.execute { tool.countDown() }
        assertThat(tool.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)).isTrue()
    }

    /**
     * Une ouverture annulée pendant que sa copie tourne attend sa fin (point 9) : la copie passe un point d'annulation,
     * puis rend la main plus tard ; la session ne finit qu'après elle, et PdfRenderer ne reçoit pas de copie.
     */
    @Test
    fun anOpeningCancelledWhileItsCopyRunsWaitsForItsEnd() {
        val entered = CountDownLatch(1)
        val ended = AtomicBoolean(false)
        val late = PdfBoxOpener { channel, password, memory, checkpoint ->
            try {
                entered.countDown()
                checkpoint()
                Thread.sleep(LATE_MILLIS)
                DocumentOpener.open(channel, password, memory, checkpoint)
            } finally {
                ended.set(true)
            }
        }
        val raster = TestOpener(originals = RasterOpening.Encrypted, spoilsOnRefusal = false)
        val session = opening(Corpus.file(OWNER_ONLY), password = null, rulesInThisProcess(raster, pdfBox = late))
        assertThat(entered.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)).isTrue()

        session.session.cancel()

        assertThat(awaited(session.listener.notOpened).end).isEqualTo(JobEnd.Cancelled)
        assertThat(ended.get()).isTrue()
        assertThat(raster.given.map { it.copy }).containsExactly(false)
    }

    /** Une session ouverte rend pendant qu'une autre fait sa copie : la copie ne prend pas le verrou de rendu (point 5). */
    @Test
    fun anotherSessionRendersWhileACopyIsMade() {
        val witness = opening(document, password = null, rulesInThisProcess())
        val binder = awaited(witness.listener.opened)
        val copy = Gate()
        val raster = TestOpener(originals = RasterOpening.Encrypted, spoilsOnRefusal = false)
        val copying = opening(Corpus.file(OWNER_ONLY), password = null, rulesInThisProcess(raster, pdfBox = copy.opener()))
        try {
            assertThat(copy.reached()).isTrue()
            val rendering = scope.async(Dispatchers.IO) { binder.render(0, FRAME).result }

            assertThat(runBlocking { withTimeout(TIMEOUT_MILLIS) { rendering.await() } })
                .isInstanceOf(RenderResult.Rendered::class.java)
        } finally {
            copy.open()
        }
        awaited(copying.listener.opened)
        released(copying)
        released(witness)
    }

    /** La session de [file] demandée avec [password], servie ici selon [rules], que [releaseAll] libère au besoin. */
    private fun opening(file: File, password: Password?, rules: SessionRules): Served {
        val listener = HeldListener()
        val session = servedInThisProcess(listener, rawRequest(password = password), opener(file), rules)
        served += session
        return Served(session, listener)
    }

    /** Chaque page de [served] (au plus [MAX_PAGES]) se rend comme PdfRenderer dessine celle de [expected]. */
    private fun assertRendersAs(served: Served, expected: File, name: String) {
        val binder = awaited(served.listener.opened)
        rendererOf(expected).use { renderer ->
            assertWithMessage(name).that(served.listener.pages).isEqualTo(renderer.pageCount)
            for (page in 0 until minOf(renderer.pageCount, MAX_PAGES)) {
                val rendered = binder.render(page, FRAME).result as RenderResult.Rendered
                assertWithMessage("$name, page $page").that(rendered.image.sameAs(reference(renderer, page, FRAME))).isTrue()
            }
        }
    }

    /** [served] fermée, et sa libération vue. */
    private fun released(served: Served) {
        served.session.close()
        awaited(served.listener.released)
    }

    /** Une page marquée, hybride et compressée, révisée par Pivoter : Android 11 à 15 n'en voient pas la révision. */
    private fun hiddenRevision(): File {
        val input = MarkedPage.write(File(folder, "hybride.pdf"), Table.HYBRID, compressed = true)
        return MarkedPage.revised(input, File(folder, "hybride-revision.pdf"))
    }

    /** Une session servie ici ([session]), et son écouteur ([listener]). */
    private class Served(val session: ServedSession, val listener: HeldListener)

    /**
     * Une barrière : ce qui l'atteint le dit ([reached]), puis attend qu'elle s'ouvre ([open]), au plus [TIMEOUT_MILLIS].
     * Elle arrête la sonde ([prober]), l'ouverture de PdfBox de la copie ([opener]), ou l'original de PdfRenderer
     * ([pass]).
     */
    private class Gate {
        private val entered = CountDownLatch(1)
        private val go = CountDownLatch(1)

        fun reached(): Boolean = entered.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)

        fun open() = go.countDown()

        fun pass() {
            entered.countDown()
            go.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        }

        fun prober() = EncryptionProber { channel, password, memory, checkpoint ->
            pass()
            DocumentOpener.probe(channel, password, memory, checkpoint)
        }

        fun opener() = PdfBoxOpener { channel, password, memory, checkpoint ->
            pass()
            DocumentOpener.open(channel, password, memory, checkpoint)
        }
    }

    private companion object {
        const val P_REWRITTEN = "limites/chiffre-r6-p-reecrit.pdf"
        const val PERMS_WITHOUT_ADB = "limites/chiffre-r6-perms-sans-adb.pdf"
        const val MAX_PAGES = 4
        const val LATE_MILLIS = 1_500L

        /** Le refus que rend une copie que PdfBox ne fait pas ([refusingCopies]) : aucun autre ne lui ressemble. */
        val TOO_LARGE = Refusal.TooLarge(LimitKind.WORKING_BYTES, 1)
        val UNREADABLE = JobEnd.Refused(listOf(Refusal.Unreadable))
        val LOST = JobEnd.Failed(Failure.EngineStopped)

        /** L'ouverture de PdfBox d'une copie qui ne se fait pas : sa mémoire de travail au plafond. */
        val refusingCopies = PdfBoxOpener { channel, _, _, _ ->
            channel.use { throw TooLargeException(TOO_LARGE, IOException()) }
        }
    }
}

/**
 * L'ouvreur des sessions de [SessionCopyTest] : PdfRenderer, qui note ce qu'il reçoit ([given]). Pour un original ou une
 * copie, [originals] ou [copies] répondent à sa place, s'ils ne sont pas nuls ; [beforeOriginal] passe avant tout
 * original, [beforeCopy] avant toute copie. [spoilsOnRefusal], ce que le choix en sait : vrai, un refus le perd, et le
 * choix demande la copie de précaution, comme sous Android 8 ; faux, non ; nul, comme PdfRenderer. [losesOnRefusal] :
 * un refus le perd en effet ; par défaut, ce que le choix en sait.
 */
internal class TestOpener(
    private val originals: RasterOpening? = null,
    private val copies: RasterOpening? = null,
    private val spoilsOnRefusal: Boolean? = null,
    private val losesOnRefusal: Boolean = spoilsOnRefusal == true,
    private val beforeOriginal: () -> Unit = {},
    private val beforeCopy: () -> Unit = {},
) : RasterOpener {
    val given = CopyOnWriteArrayList<Given>()

    @Volatile
    private var spoiled = false

    override val takesPassword: Boolean get() = PdfRendererOpener.takesPassword
    override val refusalSpoils: Boolean get() = spoilsOnRefusal ?: PdfRendererOpener.refusalSpoils
    override val isSpoiled: Boolean get() = spoiled || PdfRendererOpener.isSpoiled

    override fun open(file: ParcelFileDescriptor, password: Password?): RasterOpening {
        val copy = Os.readlink("/proc/self/fd/${file.fd}").contains("/${Workspace.VIEW}/")
        if (copy) beforeCopy() else beforeOriginal()
        val encrypted = textOf(file).contains("/Encrypt")
        val opening = (if (copy) copies else originals) ?: PdfRendererOpener.open(file, password)
        if (losesOnRefusal && opening != RasterOpening.Lost && opening !is RasterOpening.Opened) spoiled = true
        given += Given(copy, encrypted, opened = opening is RasterOpening.Opened)
        return opening
    }

    /** Ce que PdfRenderer a reçu : une copie réécrite ou non, qui porte `/Encrypt` ou non, et s'il l'a ouverte. */
    data class Given(val copy: Boolean, val encrypted: Boolean, val opened: Boolean)
}
