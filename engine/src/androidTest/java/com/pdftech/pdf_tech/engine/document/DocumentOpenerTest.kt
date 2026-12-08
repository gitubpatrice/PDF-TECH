package com.pdftech.pdf_tech.engine.document

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.security.Security

/**
 * L'ouverture unique (R-14) et les faits (R-15) sur le corpus, sous Android : chaque fait comparé à ce que le
 * générateur du corpus a relu par pikepdf (`corpus/FACTS.json`), chaque refus nommé, et tout fermé, quoi qu'il arrive.
 */
class DocumentOpenerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scratch = File(context.cacheDir, "document-scratch")

    /** Tout en fichiers de travail : leur ménage se voit. */
    private val onDisk: MemoryUsageSetting get() = MemoryUsageSetting.setupTempFileOnly().setTempDir(scratch)

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        scratch.deleteRecursively()
        scratch.mkdirs()
    }

    @Test
    fun everySoundFileOpensWithTheFactsItsProducerReadBack() {
        val sound = Corpus.facts.filterValues { !it.damaged && it.encryption?.filter != PUBLIC_KEY }
        assertCovers(sound.values)

        for ((name, expected) in sound) {
            val password = expected.encryption?.user?.takeIf { it.isNotEmpty() }?.let(::Password)
            opened(name, password).use { document ->
                val facts = document.facts
                val signatures = facts.signatures
                assertWithMessage("$name : pages").that(facts.pages).isEqualTo(expected.pages)
                assertWithMessage("$name : signatures").that(signatures.signatures).isEqualTo(expected.signatures)
                assertWithMessage("$name : certification").that(signatures.certification).isEqualTo(expected.certification)
                assertWithMessage("$name : droits d'usage").that(signatures.usageRights).isEqualTo(expected.usageRights)
                assertWithMessage("$name : ajouts seulement").that(signatures.appendOnly).isEqualTo(expected.appendOnly)
                assertWithMessage("$name : /Perms").that(signatures.hasPermissions).isEqualTo(expected.perms)
                assertWithMessage("$name : structure").that(facts.structureSound).isEqualTo(expected.structureSound)
                assertEncryption(name, facts.encryption, expected.encryption)
            }
        }
    }

    @Test
    fun anEncryptedFileOpenedByItsOwnerGivesEveryRightAndItsUserPasswordWhereTheNormKeepsIt() {
        val encrypted = standardEncrypted()
        // Les deux branches de la règle : /O qui contient le mot de passe utilisateur (R2 à R4), et les empreintes de R5
        // et R6, où un mot de passe utilisateur non vide et distinct ne se retrouve pas.
        assertThat(encrypted.values.any { it.revision!! <= LAST_RC4_REVISION }).isTrue()
        assertThat(encrypted.values.any { it.revision!! > LAST_RC4_REVISION && it.user!!.isNotEmpty() }).isTrue()

        for ((name, expected) in encrypted) {
            opened(name, Password(expected.owner!!)).use { document ->
                val read = checkNotNull(document.facts.encryption) { name }
                val user = expected.user!!
                val recoverable = expected.revision!! <= LAST_RC4_REVISION || user.isEmpty() || user == expected.owner
                assertWithMessage("$name : propriétaire").that(read.openedAsOwner).isTrue()
                assertWithMessage("$name : droits").that(read.rights).isEqualTo(Rights.ALL)
                assertWithMessage("$name : mot de passe utilisateur")
                    .that(read.userPassword).isEqualTo(if (recoverable) Password(user) else null)
                assertWithMessage("$name : rechiffrable").that(read.canReencrypt).isEqualTo(recoverable)
            }
        }
    }

    @Test
    fun anEncryptedFileAsksForItsPasswordThenSaysAWrongOneIsWrong() {
        val locked = standardEncrypted().filterValues { it.user!!.isNotEmpty() }
        assertThat(locked).isNotEmpty()

        for (name in locked.keys) {
            assertWithMessage(name).that(refusal(name, null)).isEqualTo(Refusal.PasswordRequired)
            assertWithMessage(name).that(refusal(name, Password("pas-le-bon"))).isEqualTo(Refusal.WrongPassword)
        }
    }

    @Test
    fun aFileEncryptedForCertificatesIsRefusedWithoutTouchingTheCryptographyProviders() {
        val name = Corpus.facts.filterValues { it.encryption?.filter == PUBLIC_KEY }.keys.single()
        val providers = providers()

        assertThat(refusal(name, null)).isEqualTo(Refusal.CertificateEncryption)
        assertThat(refusal(name, Password("un-mot-de-passe"))).isEqualTo(Refusal.CertificateEncryption)
        // Le seul code de PdfBox qui change les fournisseurs retire « BC » et installe BouncyCastle (D-055).
        assertThat(providers()).containsExactlyElementsIn(providers).inOrder()
    }

    @Test
    fun noDamagedFileLetsAnExceptionOut() {
        val damaged = Corpus.facts.filterValues { it.damaged }.keys
        assertThat(damaged).isNotEmpty()

        for (name in damaged) {
            val (opening, channel) = open(name, null)
            when (opening) {
                // PdfBox répare sans le dire ce qu'il peut ; ce qu'il ouvre ainsi a ses faits.
                is Opening.Opened -> opening.document.close()
                is Opening.Refused -> assertWithMessage(name).that(opening.reason).isEqualTo(Refusal.Unreadable)
            }
            assertWithMessage("$name : fermé").that(channel.isOpen).isFalse()
        }
    }

    @Test
    fun anOpenedDocumentClosesWithItsDescriptorAndItsScratchFiles() {
        val (opening, channel) = open("texte-latin.pdf", null, onDisk)
        val document = (opening as Opening.Opened).document
        // Le fichier de travail existe pendant l'ouverture : la vérification qui suit n'est pas vide.
        assertThat(scratch.list()).isNotEmpty()

        document.close()

        assertThat(document.document.document.isClosed).isTrue()
        assertThat(channel.isOpen).isFalse()
        assertThat(scratch.list()).isEmpty()
    }

    @Test
    fun aRefusedFileIsClosedWithItsScratchFiles() {
        val name = standardEncrypted().filterValues { it.user!!.isNotEmpty() }.keys.first()
        val (opening, channel) = open(name, null, onDisk)

        assertThat(opening).isInstanceOf(Opening.Refused::class.java)
        assertThat(channel.isOpen).isFalse()
        assertThat(scratch.list()).isEmpty()
    }

    @Test
    fun anOpeningThatCannotStartStillClosesTheDescriptorItWasGiven() {
        val channel = channel("texte-latin.pdf")
        val missing = MemoryUsageSetting.setupTempFileOnly().setTempDir(File(scratch, "absent"))

        assertThrows(IOException::class.java) { DocumentOpener.open(channel, null, missing) {} }

        assertThat(channel.isOpen).isFalse()
    }

    @Test
    fun aFileShortenedBeforeItsFactsAreReadIsRefusedAsUnreadable() {
        // PdfBox 2.0 analyse tout le document d'un coup ; le contrôle de structure relit ensuite le fichier. Le
        // fichier est raccourci à la première lecture de ce contrôle : celle-ci échoue, et avec elle les faits.
        val file = File(context.cacheDir, "raccourci.pdf").apply { writeBytes(Corpus.file("texte-latin.pdf").readBytes()) }
        val channel = RandomAccessFile(file, "r").channel
        var shortened = false
        val shorten = {
            if (!shortened && Throwable().stackTrace.any { it.className == ChannelBytes::class.java.name }) {
                RandomAccessFile(file, "rw").use { it.setLength(SHORTENED_LENGTH) }
                shortened = true
            }
        }

        val opening = DocumentOpener.open(channel, null, onDisk, shorten)

        assertThat(shortened).isTrue()
        assertThat((opening as? Opening.Refused)?.reason).isEqualTo(Refusal.Unreadable)
        assertThat(channel.isOpen).isFalse()
        assertThat(scratch.list()).isEmpty()
    }

    @Test
    fun anOpeningCancelledByItsCheckpointClosesEverythingAndLetsTheCancellationOut() {
        val channel = channel("long-250p.pdf")
        var checkpoints = 0

        assertThrows(JobCancelledException::class.java) {
            DocumentOpener.open(channel, null, onDisk) {
                if (++checkpoints > CHECKPOINTS_BEFORE_CANCEL) throw JobCancelledException()
            }
        }

        assertThat(checkpoints).isGreaterThan(CHECKPOINTS_BEFORE_CANCEL)
        assertThat(channel.isOpen).isFalse()
        assertThat(scratch.list()).isEmpty()
    }

    private fun channel(name: String): FileChannel = RandomAccessFile(Corpus.file(name), "r").channel

    private fun open(
        name: String,
        password: Password?,
        memory: MemoryUsageSetting = PdfMemory.setting(scratch),
    ): Pair<Opening, FileChannel> {
        val channel = channel(name)
        return DocumentOpener.open(channel, password, memory) {} to channel
    }

    private fun opened(name: String, password: Password?): OpenedDocument {
        val opening = open(name, password).first
        assertWithMessage(name).that(opening).isInstanceOf(Opening.Opened::class.java)
        return (opening as Opening.Opened).document
    }

    /** Le motif du refus ; un document ouvert fait échouer le test. */
    private fun refusal(name: String, password: Password?): Refusal {
        val opening = open(name, password).first
        if (opening is Opening.Opened) opening.document.close()
        assertWithMessage(name).that(opening).isInstanceOf(Opening.Refused::class.java)
        return (opening as Opening.Refused).reason
    }

    private fun standardEncrypted(): Map<String, ExpectedEncryption> = Corpus.facts
        .filterValues { !it.damaged && it.encryption?.filter == STANDARD }
        .mapValues { it.value.encryption!! }

    private fun providers(): List<String> = Security.getProviders().map { "${it.name} ${it.javaClass.name}" }

    private fun assertEncryption(name: String, read: EncryptionFacts?, expected: ExpectedEncryption?) {
        if (expected == null) {
            assertWithMessage("$name : chiffrement").that(read).isNull()
            return
        }
        checkNotNull(read) { "$name : chiffrement non lu" }
        assertWithMessage("$name : révision").that(read.revision).isEqualTo(expected.revision)
        assertWithMessage("$name : droits utilisateur")
            .that(read.userRights.granted.map(Right::id).toSet()).isEqualTo(expected.userRights)
        // Ouvert par le mot de passe utilisateur (le vide, sans mot de passe d'ouverture).
        assertWithMessage("$name : propriétaire").that(read.openedAsOwner).isFalse()
        assertWithMessage("$name : mot de passe utilisateur").that(read.userPassword).isNull()
    }

    /** Le corpus éprouve chaque sorte de fait : sans quoi ces tests passeraient à vide. */
    private fun assertCovers(files: Collection<FileFacts>) {
        val kinds = mapOf<String, (FileFacts) -> Boolean>(
            "chiffré" to { it.encryption != null },
            "sans mot de passe d'ouverture" to { it.encryption?.user == "" },
            "signé" to { it.signatures!! > 0 },
            "certifié" to { it.certification != null },
            "droits d'usage seuls" to { it.usageRights!! && it.signatures == 0 && it.certification == null },
            "structure à réparer" to { it.structureSound == false },
        )
        for ((kind, test) in kinds) assertWithMessage("le corpus a un fichier $kind").that(files.any(test)).isTrue()
    }

    private companion object {
        const val STANDARD = "Standard"
        const val PUBLIC_KEY = "Adobe.PubSec"
        const val LAST_RC4_REVISION = 4
        const val CHECKPOINTS_BEFORE_CANCEL = 2
        const val SHORTENED_LENGTH = 100L
    }
}
