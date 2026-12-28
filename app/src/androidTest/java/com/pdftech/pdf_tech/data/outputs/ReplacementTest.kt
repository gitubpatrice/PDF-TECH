package com.pdftech.pdf_tech.data.outputs

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.FickleProvider.Mood
import com.pdftech.pdf_tech.testing.giveBackAllAccess
import com.pdftech.pdf_tech.testing.newClaims
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Remplacer un document qui contient quelque chose (D-063, E4 bis, E5 et E8), par la vraie porte, chez un fournisseur
 * d'essai tenu ici pour un fournisseur de l'appareil ; puis ce qu'en retrouve le démarrage suivant quand l'appli est morte
 * en route. Une seule question : le contenu d'avant peut-il se perdre ?
 */
class ReplacementTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val resolver = context.contentResolver
    private val documents = FickleDocuments(resolver)
    private val local = ChosenDocuments(context, setOf(documents.authority))
    private val claims = newClaims(context)
    private val recovery = PublishTargets.recoveryFolder(context)
    private val source = File(context.cacheDir, "source.pdf")
    private val thisLife = InterruptedReplacements(context, Dispatchers.IO, claims, local)
    private val targets = PublishTargets(context, claims, thisLife::ask, local)

    @Before
    fun prepare() {
        documents.clear()
        recovery.deleteRecursively()
        source.writeBytes(OUTPUT)
    }

    @After
    fun clean() {
        documents.clear()
        recovery.deleteRecursively()
        source.delete()
        giveBackAllAccess(context)
    }

    @Test
    fun theDocumentReceivesTheOutputAndNothingIsKept() {
        val document = documents.document(NAME, ORIGINAL)

        val result = publish(document)

        assertThat(result).isEqualTo(PublishResult.Published(listOf(PublishedFile(document, NAME))))
        assertThat(documents.read(NAME)).isEqualTo(OUTPUT)
        assertNothingIsHeld(thisLife)
    }

    /** L'annulation se lit à chaque morceau de la copie : l'original n'a encore rien reçu. */
    @Test
    fun aReplacementStoppedDuringTheCopyTouchesNothing() {
        val stopped = CancellationSignal().apply { cancel() }
        val copy = File(context.cacheDir, "copie.pdf")

        val failure = runCatching { local.copyTo(documents.document(NAME, ORIGINAL), copy, stopped) }.exceptionOrNull()

        assertThat(failure).isInstanceOf(OperationCanceledException::class.java)
        assertThat(copy.length()).isEqualTo(0)
        copy.delete()
        assertThat(documents.read(NAME)).isEqualTo(ORIGINAL)
        assertNothingIsHeld(thisLife)
    }

    @Test
    fun aReplacementThatFailsPutsTheOriginalBack() {
        val document = documents.document(NAME, ORIGINAL)
        documents.mood(Mood.FullAfterAWhile)

        val result = publish(document)

        assertThat(result).isEqualTo(PublishResult.NotPublished(PublishProblem.NoRoom, left = emptyList()))
        assertThat(documents.read(NAME)).isEqualTo(ORIGINAL)
        assertNothingIsHeld(thisLife)
    }

    /** « Écrit », dit le fournisseur, et la fin manque : seule la relecture le voit. */
    @Test
    fun aProviderThatLosesTheEndIsNotBelieved() {
        val document = documents.document(NAME, ORIGINAL)
        documents.mood(Mood.LosesTheEnd)

        val result = publish(document)

        assertThat(result).isEqualTo(PublishResult.NotPublished(PublishProblem.Other, left = emptyList()))
        assertThat(documents.read(NAME)).isEqualTo(ORIGINAL)
        assertNothingIsHeld(thisLife)
    }

    /** La moitié d'un document prise pour lui entier serait, à la remise, tout ce qu'il en reste. */
    @Test
    fun aDocumentThatBreaksWhileItIsCopiedIsNotTouched() {
        val document = documents.document(NAME, ORIGINAL)
        documents.mood(Mood.BreaksWhileReading)

        val result = publish(document)

        assertThat(result).isEqualTo(PublishResult.NotPublished(PublishProblem.Other, left = emptyList()))
        assertThat(documents.read(NAME)).isEqualTo(ORIGINAL)
        assertNothingIsHeld(thisLife)
    }

    /** Refusé avant son premier octet, le document est intact : ni carte, ni « pas remis », quand rien ne manque. */
    @Test
    fun aDocumentThatCannotBeWrittenIsNotInSuspense() {
        val document = documents.document(NAME, ORIGINAL)
        documents.mood(Mood.RefusesWrites)

        val result = publish(document)

        assertThat(result).isEqualTo(PublishResult.NotPublished(PublishProblem.AccessLost, left = emptyList()))
        assertThat(documents.read(NAME)).isEqualTo(ORIGINAL)
        assertNothingIsHeld(thisLife)
    }

    /** Le remplacer de nouveau prendrait pour original une écriture coupée : dans cette vie comme dans la suivante. */
    @Test
    fun aDocumentInSuspenseIsNotReplacedAgain() = runBlocking {
        val document = documents.document(NAME, LONG_ORIGINAL)
        documents.mood(Mood.FullAfterAWhile)
        publish(document)
        documents.mood(Mood.Obliging)
        val refused = PublishResult.NotPublished(PublishProblem.InUse, left = emptyList())

        assertThat(publish(document)).isEqualTo(refused)
        assertThat(thisLife.suspended.value).hasSize(1)

        val nextClaims = newClaims(context)
        val next = InterruptedReplacements(context, Dispatchers.IO, nextClaims, local)
        next.survey()
        assertThat(publish(document, PublishTargets(context, nextClaims, next::ask, local))).isEqualTo(refused)
        assertThat(Replacement.allIn(recovery)).hasSize(1)
    }

    /** La remise manquée elle aussi, l'accueil la propose tout de suite, et autant de fois qu'il le faut. */
    @Test
    fun anOriginalThatCannotBePutBackIsKeptAndOffered() = runBlocking {
        val document = documents.document(NAME, LONG_ORIGINAL)
        documents.mood(Mood.FullAfterAWhile)

        val result = publish(document)

        assertThat(result).isEqualTo(PublishResult.NotPublished(PublishProblem.NoRoom, left = listOf(NAME), unrestored = true))
        val waiting = thisLife.suspended.value.single()
        assertThat(waiting.name).isEqualTo(NAME)
        // Sans permission durable, l'appli relancée ne pourrait plus rien y remettre.
        assertThat(resolver.persistedUriPermissions.map { it.uri }).containsExactly(document)

        assertThat(thisLife.restore(waiting.id)).isFalse()
        assertThat(thisLife.suspended.value).containsExactly(waiting)

        documents.mood(Mood.Obliging)
        assertThat(thisLife.restore(waiting.id)).isTrue()
        assertThat(documents.read(NAME)).isEqualTo(LONG_ORIGINAL)
        assertNothingIsHeld(thisLife)
    }

    /** Ce que l'utilisateur en a fait depuis est à lui, et rien n'est à demander : l'appli n'y a pas touché. */
    @Test
    fun aDeathBeforeTheFirstByteLeavesTheDocumentAlone() = runBlocking {
        val since = "écrit depuis".toByteArray()
        die(touched = false, holding = since)

        val next = nextStart()

        assertThat(documents.read(NAME)).isEqualTo(since)
        assertNothingIsHeld(next)
    }

    /** Vidé, puis plus rien : personne n'a pu y travailler depuis, l'original s'y remet sans rien demander. */
    @Test
    fun aDeathThatLeftTheDocumentEmptyIsRepaired() = runBlocking {
        die(touched = true, holding = ByteArray(0))

        val next = nextStart()

        assertThat(documents.read(NAME)).isEqualTo(ORIGINAL)
        assertNothingIsHeld(next)
    }

    /** Mort entre le dernier octet et « relu » : le document est entier, le nouveau comme l'ancien. */
    @Test
    fun aDocumentFoundWholeIsLeftAsItIs() = runBlocking {
        for (whole in listOf(OUTPUT, ORIGINAL)) {
            die(touched = true, holding = whole)

            val next = nextStart()

            assertThat(documents.read(NAME)).isEqualTo(whole)
            assertNothingIsHeld(next)
        }
    }

    /** Notre écriture coupée, ou un travail fait depuis ? L'utilisateur seul le sait : rien n'est touché sans sa réponse. */
    @Test
    fun aDocumentThatMayHoldWorkIsNeverOverwrittenWithoutAsking() = runBlocking {
        val cut = OUTPUT.copyOf(70_000)
        die(touched = true, holding = cut)
        nextStart()

        val next = nextStart()

        assertThat(next.suspended.value.map { it.name }).containsExactly(NAME)
        assertThat(documents.read(NAME)).isEqualTo(cut)
        assertThat(next.restore(next.suspended.value.single().id)).isTrue()
        assertThat(documents.read(NAME)).isEqualTo(ORIGINAL)
        assertNothingIsHeld(next)
    }

    /** La première ligne coupée, l'original n'a pas été touché : il n'y a rien à demander. */
    @Test
    fun aJournalCutInItsFirstLineAsksNothing() = runBlocking {
        plant(journal = "{\"document\":\"content:")

        assertNothingIsHeld(nextStart())
    }

    /** Abîmé, il ne dit plus où remettre la copie : elle se propose, et ne s'efface que sur demande. */
    @Test
    fun anUnreadableJournalStillOffersItsCopy() = runBlocking {
        plant(journal = "illisible\n{\"touched\":true}\n")

        val next = nextStart()

        val waiting = next.suspended.value.single()
        assertThat(waiting.name).isNull()
        assertThat(next.restore(waiting.id)).isFalse()
        assertThat(next.copy(waiting.id).file.readBytes()).isEqualTo(ORIGINAL)

        next.delete(waiting.id)
        assertNothingIsHeld(next)
    }

    /** Une copie abîmée ne vaut plus rien, et le document, lui, contient quelque chose. */
    @Test
    fun aDamagedCopyOverwritesNothing() = runBlocking {
        val cut = OUTPUT.copyOf(70_000)
        die(touched = true, holding = cut)
        Replacement.allIn(recovery).single().copy.appendText("abîmée")

        val next = nextStart()

        assertThat(next.restore(next.suspended.value.single().id)).isFalse()
        assertThat(documents.read(NAME)).isEqualTo(cut)
        assertThat(next.suspended.value).hasSize(1)
    }

    /** L'appli morte avant d'ouvrir l'original en écriture, ou après, et le document contenant alors [holding]. */
    private fun die(touched: Boolean, holding: ByteArray) {
        val document = documents.document(NAME, ORIGINAL)
        // Jamais fermée : c'est ce que laisse une mort.
        PublishTargets(context, newClaims(context), suspended = {}, local)
            .open(Destination.ChosenDocument(document), count = 1, CancellationSignal())
            .create("demandé.pdf", PDF)
            .write(source)
        if (touched) Replacement.allIn(recovery).single().touched()
        documents.document(NAME, holding)
    }

    /** Un remplacement dont il ne reste que [journal], et la copie. */
    private fun plant(journal: String) {
        recovery.mkdirs()
        File(recovery, "remplacement-essai").writeText(journal)
        File(recovery, "copie-essai").writeBytes(ORIGINAL)
    }

    private suspend fun nextStart() =
        InterruptedReplacements(context, Dispatchers.IO, newClaims(context), local).also { it.settle(it.survey()) }

    private fun publish(document: Uri, targets: PublishTargets = this.targets): PublishResult = runBlocking {
        val gate = StartupGate().apply { open() }
        val outputs = listOf(NamedOutput(OutputFile("sortie", OutputKind.PDF), "demandé.pdf"))
        OutputPublisher(gate, Dispatchers.IO, targets::open, { error("rien ne s'efface") }) { _, _ -> source }
            .publish(WorkspaceRef("essai"), outputs, Destination.ChosenDocument(document))
    }

    /** Ni journal, ni copie, ni permission gardée, et rien à demander. */
    private fun assertNothingIsHeld(life: InterruptedReplacements) {
        assertThat(life.suspended.value).isEmpty()
        assertThat(recovery.list().orEmpty().toList()).isEmpty()
        assertThat(resolver.persistedUriPermissions.map { it.uri }).isEqualTo(emptyList<Uri>())
    }

    private companion object {
        const val PDF = "application/pdf"
        const val NAME = "Contrat.pdf"

        // Le disque d'essai tient 100 000 octets : la sortie n'y entre pas, l'original oui, le long original non.
        val OUTPUT = ByteArray(200_000) { it.toByte() }
        val ORIGINAL = ByteArray(90_000) { (it * 7).toByte() }
        val LONG_ORIGINAL = ByteArray(150_000) { (it * 7).toByte() }
    }
}
