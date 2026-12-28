package com.pdftech.pdf_tech.startup

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.PdfTechApplication
import com.pdftech.pdf_tech.core.AppProcess
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.data.outputs.DocumentClaims
import com.pdftech.pdf_tech.data.outputs.DocumentLease
import com.pdftech.pdf_tech.data.outputs.InterruptedPublications
import com.pdftech.pdf_tech.data.outputs.InterruptedReplacements
import com.pdftech.pdf_tech.data.outputs.PublishTargets
import com.pdftech.pdf_tech.data.work.WorkFolders
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.FickleProvider.Mood
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Le démarrage de l'appli (D-063, B4), avec le vrai `:pdf`. Le processus du test est le principal, déjà démarré : un second
 * [AppStartup], fait à la main, y rejoue une vie suivante de l'appli.
 */
class AppStartupTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val root = WorkspaceRef.rootIn(context)
    private val connections = mutableListOf<ServiceConnection>()
    private val documents = FickleDocuments(context.contentResolver)

    @Before
    fun prepare() = documents.clear()

    @After
    fun clean() {
        documents.clear()
        DocumentLease.giveBackForgotten(context.contentResolver, DocumentClaims())
        PublishTargets.recoveryFolder(context).deleteRecursively()
        connections.forEach(context::unbindService)
        root.listFiles()?.forEach { it.deleteRecursively() }
    }

    /** L'appli installée ouvre d'elle-même la barrière de son graphe : sans cela, aucun outil ne commencerait. */
    @Test
    fun theAppItselfOpensItsGate() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PdfTechApplication>()

        withTimeout(OPENING_MILLIS) { app.startup.gate.await() }
    }

    /** À l'ouverture de la barrière, l'orphelin est mort, et ce qu'il a laissé est effacé. */
    @Test
    fun aNewLifeStopsTheOrphanAndPurgesItsWorkBeforeOpeningTheGate() = runBlocking {
        startEngine()
        val orphan = checkNotNull(enginePid()) { ":pdf n'a pas démarré" }
        File(root, "reste/input").mkdirs()
        val gate = StartupGate()

        startupWith(gate).begin(AppProcess.Main)
        withTimeout(OPENING_MILLIS) { gate.await() }

        assertThat(enginePid()).isNotEqualTo(orphan)
        assertThat(root.list()).isEmpty()
    }

    /** Ce qu'une publication interrompue a laissé est relevé devant la barrière, et réglé derrière. */
    @Test
    fun aNewLifeSettlesTheInterruptedPublications() = runBlocking {
        // Mort en écrivant sa première ligne : ce journal ne nomme rien, il n'a plus qu'à disparaître.
        val journal = File(PublishTargets.recoveryFolder(context).apply { mkdirs() }, "publication-coupée")
        journal.writeText("{\"chosen\":\"content")

        startupWith(StartupGate()).begin(AppProcess.Main)

        withTimeout(OPENING_MILLIS) { while (journal.exists()) delay(POLL_MILLIS) }
    }

    /** De même pour un remplacement : une copie sans journal vient d'une mort avant que l'original ne soit touché. */
    @Test
    fun aNewLifeSettlesTheInterruptedReplacements() = runBlocking {
        val copy = File(PublishTargets.recoveryFolder(context).apply { mkdirs() }, "copie-seule").apply { writeText("avant") }

        startupWith(StartupGate()).begin(AppProcess.Main)

        withTimeout(OPENING_MILLIS) { while (copy.exists()) delay(POLL_MILLIS) }
    }

    /** Un fournisseur qui ne répond pas ne retient que ce qui est à lui : la carte d'un document à remettre paraît. */
    @Test
    fun aMuteProviderHoldsNothingElseBack() = runBlocking {
        val mute = documents.document("muet.pdf")
        documents.mood(Mood.NeverAnswers)
        val recovery = PublishTargets.recoveryFolder(context).apply { mkdirs() }
        File(recovery, "publication-muette")
            .writeText("{\"chosen\":\"$mute\",\"expected\":1}\n{\"created\":\"$mute\",\"name\":\"muet.pdf\"}\n")
        val copy = File(recovery, "copie-seule").apply { writeText("avant") }

        startupWith(StartupGate()).begin(AppProcess.Main)

        withTimeout(OPENING_MILLIS) { while (copy.exists()) delay(POLL_MILLIS) }
    }

    /**
     * Une mort juste après avoir pris la permission d'un document, et avant de l'avoir noté : aucun journal ne la nomme. Celle
     * d'un document à reprendre, elle, reste : sans elle, rien ne pourrait plus y être remis.
     */
    @Test
    fun aNewLifeGivesBackThePermissionsThatNothingNames() = runBlocking<Unit> {
        val resolver = context.contentResolver
        val forgotten = documents.document("oublié.pdf")
        val named = documents.document("nommé.pdf", "à moitié".toByteArray())
        listOf(forgotten, named).forEach { DocumentLease.take(resolver, DocumentClaims(), it) }
        val journal = File(PublishTargets.recoveryFolder(context).apply { mkdirs() }, "publication-nommée")
        journal.writeText("{\"chosen\":\"$named\",\"expected\":2}\n{\"created\":\"$named\",\"name\":\"nommé.pdf\"}\n")
        val gate = StartupGate()

        startupWith(gate).begin(AppProcess.Main)
        withTimeout(OPENING_MILLIS) { gate.await() }

        assertThat(resolver.persistedUriPermissions.map { it.uri }).containsExactly(named)
    }

    /** Un processus au nom illisible sert, mais n'efface rien : il pourrait ne pas être le principal. */
    @Test
    fun anUnnamedProcessOpensTheGateAndErasesNothing() = runBlocking {
        val left = File(root, "reste").apply { mkdirs() }
        val gate = StartupGate()

        startupWith(gate).begin(AppProcess.Unknown)
        withTimeout(OPENING_MILLIS) { gate.await() }

        assertThat(left.isDirectory).isTrue()
    }

    /** `:pdf` démarre sans graphe ni purge : l'espace qu'on vient de lui confier y survit (R-02). */
    @Test
    fun theEngineProcessPurgesNothingWhenItStarts() = runBlocking {
        val lent = File(root, "prêté").apply { mkdirs() }

        enginePid()?.let(Process::killProcess)
        startEngine()
        // La purge court en tâche de fond : dans `:pdf`, elle aurait eu ce temps pour passer.
        Thread.sleep(PURGE_MILLIS)

        assertThat(lent.isDirectory).isTrue()
    }

    private fun startupWith(gate: StartupGate): AppStartup {
        val scope = CoroutineScope(Dispatchers.Default)
        val work = WorkFolders(context, gate, Dispatchers.IO, scope, busyMillis = 0)
        val claims = DocumentClaims()
        val publications = InterruptedPublications(context, Dispatchers.IO, claims)
        return AppStartup(context, gate, work, publications, InterruptedReplacements(context, Dispatchers.IO, claims), scope)
    }

    private fun startEngine() {
        val connected = CountDownLatch(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) = connected.countDown()

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        val service = Intent().setClassName(context, "com.pdftech.pdf_tech.engine.service.EngineService")
        check(context.bindService(service, connection, Context.BIND_AUTO_CREATE)) { "service du moteur introuvable" }
        connections += connection
        check(connected.await(OPENING_MILLIS, TimeUnit.MILLISECONDS)) { ":pdf n'a pas démarré" }
    }

    private fun enginePid(): Int? = context.getSystemService(ActivityManager::class.java)
        .runningAppProcesses
        ?.firstOrNull { it.processName == "${context.packageName}:pdf" }
        ?.pid

    private companion object {
        const val OPENING_MILLIS = 15_000L
        const val PURGE_MILLIS = 1_000L
        const val POLL_MILLIS = 20L
    }
}
