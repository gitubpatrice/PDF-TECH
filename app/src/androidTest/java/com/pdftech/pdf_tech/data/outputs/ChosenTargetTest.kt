package com.pdftech.pdf_tech.data.outputs

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.FickleProvider.Mood
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * « Enregistrer sous… » (D-063, D4, D5, E4), par la vraie porte, chez un fournisseur d'une autre appli dont le test choisit
 * le caprice ; puis ce qu'en retrouve le démarrage suivant quand l'appli est morte en route.
 */
class ChosenTargetTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val resolver = context.contentResolver
    private val documents = FickleDocuments(resolver)
    private val recovery = PublishTargets.recoveryFolder(context)
    private val source = File(context.cacheDir, "source.pdf")
    private val publisher = OutputPublisher(
        gate = StartupGate().apply { open() },
        io = Dispatchers.IO,
        targetOf = PublishTargets(context)::open,
        fileOf = { _, _ -> source },
    )

    @Before
    fun prepare() {
        documents.clear()
        recovery.deleteRecursively()
        source.writeBytes(BYTES)
    }

    @After
    fun clean() {
        documents.clear()
        recovery.deleteRecursively()
        source.delete()
        resolver.persistedUriPermissions.forEach { PermissionLease.release(resolver, it.uri) }
    }

    @Test
    fun anEmptyChosenDocumentReceivesTheOutput() {
        val document = documents.document("Contrat.pdf")

        val result = publish(Destination.ChosenDocument(document))

        assertThat(result).isEqualTo(PublishResult.Published(listOf(PublishedFile(document, "Contrat.pdf"))))
        assertThat(documents.read("Contrat.pdf")).isEqualTo(BYTES)
        assertNothingIsHeld()
    }

    /** Le sélecteur rend le document existant quand l'utilisateur dit « remplacer » : l'ouvrir en écriture le viderait. */
    @Test
    fun aDocumentThatHoldsSomethingIsRefusedAndKept() {
        val document = documents.document("Contrat.pdf", "à l'utilisateur".toByteArray())
        documents.mood(Mood.LiesAboutSizes)

        val result = publish(Destination.ChosenDocument(document))

        assertThat(result).isEqualTo(PublishResult.NotPublished(PublishProblem.AlreadyThere, left = emptyList()))
        assertThat(documents.read("Contrat.pdf")).isEqualTo("à l'utilisateur".toByteArray())
        assertNothingIsHeld()
    }

    @Test
    fun severalOutputsLandInTheChosenFolder() {
        val result = publish(Destination.ChosenFolder(documents.grantTree()), "a.pdf", "b.pdf")

        assertThat((result as PublishResult.Published).files.map { it.name }).containsExactly("a.pdf", "b.pdf").inOrder()
        assertThat(documents.read("a.pdf")).isEqualTo(BYTES)
        assertThat(documents.read("b.pdf")).isEqualTo(BYTES)
        assertNothingIsHeld()
    }

    @Test
    fun aProviderThatServesAPipeReceivesEveryByte() {
        documents.mood(Mood.ServesPipes)

        publish(Destination.ChosenDocument(documents.document("Contrat.pdf")))

        // Le fournisseur finit d'écrire à son rythme : « remis au fournisseur » n'est pas « écrit ».
        val end = System.nanoTime() + PIPE_NANOS
        while (documents.read("Contrat.pdf")?.size != BYTES.size && System.nanoTime() < end) Thread.sleep(20)
        assertThat(documents.read("Contrat.pdf")).isEqualTo(BYTES)
    }

    @Test
    fun aProviderThatFillsUpSaysSoAndNothingIsLeft() {
        documents.mood(Mood.FullAfterAWhile)

        val result = publish(Destination.ChosenFolder(documents.grantTree()), "a.pdf", "b.pdf")

        assertThat(result).isEqualTo(PublishResult.NotPublished(PublishProblem.NoRoom, left = emptyList()))
        assertThat(documents.read("a.pdf")).isNull()
        assertNothingIsHeld()
    }

    @Test
    fun whatTheProviderKeepsIsNamed() {
        documents.mood(Mood.KeepsWhatItHas)

        val result = publish(Destination.ChosenDocument(documents.document("Contrat.pdf")))

        assertThat(result).isEqualTo(PublishResult.NotPublished(PublishProblem.NoRoom, left = listOf("Contrat.pdf")))
        assertNothingIsHeld()
    }

    /**
     * L'appli morte pendant une publication de quatre sorties : la première finie, la deuxième vide, la troisième coupée. La
     * vide s'efface ; la finie et la coupée restent, et l'accueil les dit, tant que l'utilisateur ne l'a pas lu.
     */
    @Test
    fun theNextStartRemovesWhatIsEmptyAndTellsTheRest() = runBlocking {
        val target = open(Destination.ChosenFolder(documents.grantTree()), count = 4)
        target.create("finie.pdf", PDF).write(source) {}
        // Morte juste après avoir noté le document, avant le premier octet : le point d'arrêt précède la première lecture.
        runCatching { target.create("vide.pdf", PDF).write(source) { error("mort") } }
        documents.mood(Mood.FullAfterAWhile)
        runCatching { target.create("coupée.pdf", PDF).write(source) {} }
        documents.mood(Mood.Obliging)
        // Sans permission durable, l'appli relancée n'aurait plus accès à rien de tout cela.
        assertThat(resolver.persistedUriPermissions.map { it.uri }).containsExactly(documents.tree)

        val interrupted = nextStart()

        val left = interrupted.publications.value.single()
        assertThat(left.expected).isEqualTo(4)
        assertThat(left.published).isEqualTo(1)
        assertThat(left.incomplete).containsExactly("coupée.pdf")
        assertThat(documents.read("vide.pdf")).isNull()
        assertThat(documents.read("finie.pdf")).isEqualTo(BYTES)
        assertThat(documents.read("coupée.pdf")).isNotNull()
        assertThat(nextStart().publications.value).hasSize(1)

        interrupted.dismiss(left.id)
        assertThat(interrupted.publications.value).isEmpty()
        assertThat(nextStart().publications.value).isEmpty()
        assertNothingIsHeld()
    }

    /** Rien d'écrit, ou tout : il n'y a rien à dire, et rien n'en reste. */
    @Test
    fun aPublicationThatLeftNothingUnfinishedIsForgotten() = runBlocking {
        open(Destination.ChosenDocument(documents.document("Contrat.pdf")), count = 1)
            .create("Contrat.pdf", PDF)
            .write(source) {}
        runCatching {
            open(Destination.ChosenDocument(documents.document("vide.pdf")), count = 1).create("vide.pdf", PDF)
                .write(source) { error("mort") }
        }

        assertThat(nextStart().publications.value).isEmpty()

        assertThat(documents.read("Contrat.pdf")).isEqualTo(BYTES)
        assertThat(documents.read("vide.pdf")).isNull()
        assertNothingIsHeld()
    }

    private suspend fun nextStart() = InterruptedPublications(context, Dispatchers.IO).also { it.settle(it.survey()) }

    /** Ouvre la destination comme la porte, sans jamais la fermer : ce que laisse une mort. */
    private fun open(destination: Destination, count: Int) = PublishTargets(context).open(destination, count)

    private fun publish(destination: Destination, vararg names: String): PublishResult = runBlocking {
        val outputs = names.ifEmpty { arrayOf("demandé.pdf") }.mapIndexed { i, name ->
            NamedOutput(OutputFile("sortie-$i", OutputKind.PDF), name)
        }
        publisher.publish(WorkspaceRef("essai"), outputs, destination)
    }

    /** Ni journal, ni permission gardée. */
    private fun assertNothingIsHeld() {
        assertThat(recovery.list().orEmpty().toList()).isEmpty()
        assertThat(resolver.persistedUriPermissions.map { it.uri }).isEqualTo(emptyList<Uri>())
    }

    private companion object {
        const val PDF = "application/pdf"
        const val PIPE_NANOS = 5_000_000_000L
        val BYTES = ByteArray(200_000) { it.toByte() }
    }
}
