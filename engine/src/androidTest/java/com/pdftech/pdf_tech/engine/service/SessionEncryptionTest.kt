package com.pdftech.pdf_tech.engine.service

import android.graphics.Bitmap
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.Rendering
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.write.Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.io.File

/**
 * Les chiffrés des sessions (D-062, B.5.2) : la sonde de chiffrement et le choix du rendu (points 1 et 2), ce que
 * chaque chiffré ouvre et par où ; la place de la sonde en tête de la voie « outil » (point 4), et son annulation
 * (point 5), en file, en cours, ou jamais lue ([ProbeEncryption]). Les refus de la sonde, qui ne vont jamais à
 * PdfRenderer, sont dans [SessionTest].
 */
internal class SessionEncryptionTest : SessionHarness() {
    /**
     * Un chiffré « propriétaire seul » s'ouvre sans mot de passe, quel que soit celui donné (il ne sert qu'à l'analyse),
     * et se rend comme PdfRenderer le dessine.
     */
    @Test
    fun aFileThatOpensWithTheEmptyUserPasswordRendersWhicheverPasswordIsGiven() {
        val file = Corpus.file(OWNER_ONLY)
        val (_, owner) = passwordsOf(OWNER_ONLY)

        for (password in listOf(null, Password(WRONG_PASSWORD), owner)) {
            val session = open(file, password = password)
            assertThat(session.hidesRevisions).isFalse()
            assertRendersAsPdfRenderer(session, file = file)
            closed(session)
        }
    }

    /**
     * Un chiffré qui exige un mot de passe s'ouvre avec le sien, utilisateur ou propriétaire, sous un propriétaire vide
     * aussi : à partir d'Android 15, l'original, le mot de passe passé à PdfRenderer (`LoadParams`, point 7). Avant,
     * refusé sans aller à PdfRenderer, jusqu'à la copie de B.5.3 : une session ouverte rend toujours, dans le même
     * `:probe`.
     */
    @Test
    fun aFileThatNeedsAPasswordOpensWithItsOwnFromAndroid15() {
        val witness = open()
        val probePid = checkNotNull(pidOf(PROBE))

        for (name in listOf(ENCRYPTED, EMPTY_OWNER)) {
            val file = Corpus.file(name)
            for (password in passwordsOf(name).toList().filter { it.text.isNotEmpty() }) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    val session = open(file, password = password)
                    val rendered = render(session, 0, FRAME) as Rendering.Rendered
                    assertWithMessage(name).that(rendered.image.sameAs(referenceWith(file, password))).isTrue()
                    closed(session)
                } else {
                    assertWithMessage(name).that(openOutcome(opener(file), password = password))
                        .isEqualTo(Outcome.Refused(listOf(Refusal.PasswordRequired)))
                }
            }
        }

        assertRendersAsPdfRenderer(witness, frame = COLLECTING)
        assertThat(pidOf(PROBE)).isEqualTo(probePid)
    }

    /**
     * La sonde passe avant les tâches d'outil en file, jamais avant celle qui tourne (point 4) : derrière A, qui tourne,
     * et B, en file, l'ouverture d'un chiffré attend A seule ; A annulée, la session s'ouvre pendant que B tourne.
     */
    @Test
    fun aProbeGoesBeforeTheToolJobsWaitingButAfterTheOneRunning() {
        val (a, b) = List(2) { accepted(request(Probe.PATIENT)) }
        val running = runBlocking { withTimeout(TIMEOUT_MILLIS) { runningInTheTool(a) } }
        val waiting = scope.async(Dispatchers.IO) { jobs.run(b, readsDocument).toList() }
        Thread.sleep(WAITING_MILLIS)
        val opening = scope.async(Dispatchers.IO) { openOutcome(opener(Corpus.file(OWNER_ONLY))) }

        Thread.sleep(MARGIN_MILLIS)
        assertThat(opening.isCompleted).isFalse()
        running.cancel()

        assertThat(awaited(opening)).isInstanceOf(Outcome.Done::class.java)
        assertThat(waiting.isCompleted).isFalse()
        waiting.cancel()
    }

    /**
     * Une ouverture annulée pendant que sa sonde attend la voie finit aussitôt (point 5) : la sonde finit sans tourner,
     * le chien de garde n'arrête pas `:probe`, et la tâche qui tourne ne s'en ressent pas.
     */
    @Test
    fun anOpeningCancelledWhileItsProbeWaitsEndsAtOnce() {
        val running = runBlocking { withTimeout(TIMEOUT_MILLIS) { runningInTheTool(accepted(request(Probe.PATIENT))) } }
        val probePid = checkNotNull(pidOf(PROBE))
        val opening = scope.launch { openingOf(OWNER_ONLY, null, newWorkspace()) }
        Thread.sleep(MARGIN_MILLIS)

        runBlocking { opening.cancelAndJoin() }
        Thread.sleep(GRACE_MILLIS + DEATH_MILLIS)

        assertThat(pidOf(PROBE)).isEqualTo(probePid)
        assertThat(running.isCompleted).isFalse()
        running.cancel()
    }

    /**
     * Une ouverture annulée pendant que sa sonde tourne attend sa fin (point 5) : la sonde passe son dernier point
     * d'annulation, puis rend la main plus tard ([ProbeEncryption.LATE]) ; la session ne finit qu'après elle. Servie
     * dans ce processus, pour lire l'ordre des deux fins.
     */
    @Test
    fun anOpeningCancelledWhileItsProbeRunsWaitsForItsEnd() {
        val request = rawRequest(password = ProbeEncryption.LATE)
        val listener = HeldListener()
        val rules = rulesInThisProcess(prober = ProbeEncryption)
        val session = servedInThisProcess(listener, request, opener(Corpus.file(OWNER_ONLY)), rules)
        assertThat(waitUntil(TIMEOUT_MILLIS) { marked(request.workspace, ProbeEncryption.BLOCKED) }).isTrue()

        session.cancel()

        assertThat(awaited(listener.notOpened).end).isEqualTo(JobEnd.Cancelled)
        assertThat(marked(request.workspace, ProbeEncryption.PROBED)).isTrue()
    }

    /**
     * Une sonde qui ne lit pas son point d'annulation (PdfBox qui boucle, [ProbeEncryption.DEAF]) : l'ouverture
     * annulée, le chien de garde arrête `:probe` après la grâce (B.1).
     */
    @Test
    fun anOpeningWhoseProbeNeverYieldsGetsTheEngineStopped() {
        val workspace = newWorkspace()
        val opening = scope.launch { openingOf(OWNER_ONLY, ProbeEncryption.DEAF, workspace) }
        assertThat(waitUntil(TIMEOUT_MILLIS) { marked(workspace, ProbeEncryption.BLOCKED) }).isTrue()
        val probePid = checkNotNull(pidOf(PROBE))

        runBlocking { opening.cancelAndJoin() }

        assertThat(waitUntil(GRACE_MILLIS + DEATH_MILLIS) { pidOf(PROBE) != probePid }).isTrue()
    }

    /** L'ouverture du fichier [name] du corpus avec [password], dans [workspace], par le client des sessions. */
    private suspend fun openingOf(name: String, password: Password?, workspace: WorkspaceRef) =
        sessions.open(InputRef(0), password, workspace, analysis = false, opener(Corpus.file(name)))

    /** [session] fermée, et sa fin vue : sa place est libre pour la suivante. */
    private fun closed(session: Session) {
        session.close()
        ended(session)
    }

    /** La sonde des tests a laissé la marque [mark] dans `scratch/` de [workspace]. */
    private fun marked(workspace: WorkspaceRef, mark: String): Boolean =
        File(directoryOf(workspace), "${Workspace.SCRATCH}/$mark").exists()

    /** Ce que PdfRenderer dessine de la première page de [file] ouvert avec [password], dans ce processus. */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun referenceWith(file: File, password: Password): Bitmap {
        val params = LoadParams.Builder().setPassword(password.text).build()
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return PdfRenderer(descriptor, params).use { reference(it, 0, FRAME) }
    }
}
