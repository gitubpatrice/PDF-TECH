package com.pdftech.pdf_tech.engine.document

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.ExpectedEncryption.Companion.PUBLIC_KEY
import com.pdftech.pdf_tech.engine.document.ExpectedEncryption.Companion.STANDARD
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

/**
 * La sonde de chiffrement ([DocumentOpener.probe] ; D-062, B.5, point 2) sur le corpus : quel mot de passe ouvre
 * chaque chiffré, avec les refus de l'ouverture ([DocumentOpenerTest]), sans lire plus que ce qui prépare le
 * déchiffrement, et tout fermé, quoi qu'il arrive.
 */
class EncryptionProbeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val owned = File(context.noBackupFilesDir, "encryption-probe")
    private val scratch = File(owned, "scratch")

    /** Tout en fichiers de travail : leur ménage se voit. */
    private val onDisk = PdfMemory(scratch, Long.MAX_VALUE, TestLimits.NO_WORKING_CEILING, mainMemoryBytes = 0)

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        owned.deleteRecursively()
        scratch.mkdirs()
    }

    @After
    fun tearDown() {
        owned.deleteRecursively()
    }

    /** Un mot de passe utilisateur vide (un chiffré « propriétaire seul ») : le mot de passe vide l'ouvre, et lui seul. */
    @Test
    fun aFileThatOpensWithTheEmptyUserPasswordSaysSoWhicheverPasswordIsGiven() {
        val open = Corpus.standardEncrypted.filterValues { it.user == "" }
        assertThat(open).isNotEmpty()

        for ((name, expected) in open) {
            for (password in listOf(null, Password(WRONG), Password(expected.owner!!))) {
                assertWithMessage(name).that(probed(name, password)).isEqualTo(EncryptionProbe.OpensWithoutPassword)
            }
        }
    }

    /**
     * Deux mots de passe vides : PdfBox l'ouvre en propriétaire, et le mot de passe vide est aussi celui de
     * l'utilisateur, que PDFium essaie. Écrit par PdfBox dans le test, qui fait d'un propriétaire vide l'utilisateur.
     */
    @Test
    fun aFileWithTwoEmptyPasswordsOpensWithoutPassword() {
        val file = File(owned, "deux-vides.pdf")
        PDDocument.load(Corpus.file("texte-latin.pdf")).use { document ->
            document.protect(StandardProtectionPolicy("", "", AccessPermission()))
            document.save(file)
        }

        for (password in listOf(null, Password(WRONG))) {
            val channel = channelOf(file)
            assertThat(DocumentOpener.probe(channel, password, onDisk) {}).isEqualTo(EncryptionProbe.OpensWithoutPassword)
            assertThat(channel.isOpen).isFalse()
        }
    }

    /**
     * Un mot de passe utilisateur non vide verrouille, même sous un propriétaire vide, que PdfBox ouvre sans mot de passe
     * mais PDFium non (D-061, E2) : PdfRenderer le demanderait.
     */
    @Test
    fun aLockedFileAsksForItsPasswordSaysAWrongOneIsWrongAndOpensWithEitherOfItsOwn() {
        val locked = Corpus.standardEncrypted.filterValues { it.user!!.isNotEmpty() }
        // Les révisions de RC4 à AES-256 (SASLprep en R5 et R6), un mot de passe utilisateur qui n'est pas ASCII, et un
        // propriétaire vide.
        assertThat(locked.values.mapTo(HashSet()) { it.revision }).containsAtLeast(2, 3, 4, 5, 6)
        assertThat(locked.values.any { expected -> expected.user!!.any { it.code > ASCII } }).isTrue()
        assertThat(locked.values.any { it.owner == "" }).isTrue()

        for ((name, expected) in locked) {
            assertWithMessage(name).that(probed(name, null)).isEqualTo(EncryptionProbe.Refused(Refusal.PasswordRequired))
            for (wrong in listOf(WRONG, "pas\tle-bon")) {
                assertWithMessage(name).that(probed(name, Password(wrong)))
                    .isEqualTo(EncryptionProbe.Refused(Refusal.WrongPassword))
            }
            for (right in listOf(expected.user!!, expected.owner!!).filter(String::isNotEmpty)) {
                assertWithMessage(name).that(probed(name, Password(right))).isEqualTo(EncryptionProbe.OpensWithPassword)
            }
        }
    }

    @Test
    fun aFileEncryptedForCertificatesOrByAnUnknownHandlerIsRefusedAsSuch() {
        val certificate = Corpus.facts.filterValues { it.encryption?.filter == PUBLIC_KEY }.keys
        val unknown = Corpus.facts.filterValues { it.encryption?.filter !in setOf(null, STANDARD, PUBLIC_KEY) }.keys
        assertThat(certificate).isNotEmpty()
        assertThat(unknown).isNotEmpty()

        for ((names, reason) in listOf(certificate to Refusal.CertificateEncryption, unknown to Refusal.UnknownEncryption)) {
            for (name in names) {
                for (password in listOf(null, Password(WRONG))) {
                    assertWithMessage(name).that(probed(name, password)).isEqualTo(EncryptionProbe.Refused(reason))
                }
            }
        }
    }

    /**
     * Un chiffré abîmé ne laisse sortir aucune exception, et son mot de passe, le bon, ne lui est jamais dit faux ni
     * manquant : la sonde le dit illisible, ou ouvert par lui, et PdfRenderer en jugera.
     */
    @Test
    fun noDamagedEncryptedFileLetsAnExceptionOutNorHearsItsPasswordIsWrong() {
        val damaged = Corpus.facts.filterValues { it.damaged && it.encrypted }
        assertThat(damaged).isNotEmpty()

        for ((name, expected) in damaged) {
            assertWithMessage(name).that(probed(name, Password(expected.user!!)))
                .isAnyOf(EncryptionProbe.Unread, EncryptionProbe.OpensWithPassword)
        }
    }

    /**
     * La sonde s'arrête au déchiffrement préparé : sur un chiffré de 250 pages à table classique, elle ne charge aucun
     * flux, donc n'écrit aucun fichier de travail, quand l'ouverture, qui charge ce que `/Root` atteint, en écrit. Elle
     * lit pourtant le fichier presque entier : PdfBox y valide la position de chaque objet de la table.
     */
    @Test
    fun aProbeLoadsNoStreamWhereTheOpeningLoadsThem() {
        val file = File(owned, "long-chiffre.pdf")
        PDDocument.load(Corpus.file("long-250p.pdf")).use { document ->
            document.protect(StandardProtectionPolicy(OWNER, USER, AccessPermission()))
            document.save(file)
        }
        var probeWrote = false
        var openingWrote = false

        val probe = DocumentOpener.probe(channelOf(file), Password(USER), onDisk) {
            probeWrote = probeWrote || !scratch.list().isNullOrEmpty()
        }
        val opening = DocumentOpener.open(channelOf(file), Password(USER), onDisk) {
            openingWrote = openingWrote || !scratch.list().isNullOrEmpty()
        }

        assertThat(probe).isEqualTo(EncryptionProbe.OpensWithPassword)
        assertThat(opening).isInstanceOf(Opening.Opened::class.java)
        (opening as Opening.Opened).document.close()
        assertWithMessage("fichiers de travail pendant l'ouverture").that(openingWrote).isTrue()
        assertWithMessage("fichiers de travail pendant la sonde").that(probeWrote).isFalse()
    }

    @Test
    fun aProbeCancelledByItsCheckpointClosesEverythingAndLetsTheCancellationOut() {
        // Les appels d'une sonde qui passe : le dernier suit l'analyse, son document encore ouvert.
        var all = 0
        DocumentOpener.probe(channelOf(Corpus.file(LOCKED)), Password(USER), onDisk) { all++ }

        // Annulée au début, au milieu, puis à la fin ; elle le reste, comme une tâche.
        for (cancelledAt in listOf(1, all / 2, all)) {
            val channel = channelOf(Corpus.file(LOCKED))
            var calls = 0

            assertThrows(JobCancelledException::class.java) {
                DocumentOpener.probe(channel, Password(USER), onDisk) {
                    if (++calls >= cancelledAt) throw JobCancelledException()
                }
            }

            assertWithMessage("annulée à l'appel $cancelledAt").that(calls).isAtLeast(cancelledAt)
            assertThat(channel.isOpen).isFalse()
            assertThat(scratch.list()).isEmpty()
        }
    }

    @Test
    fun aProbeThatCannotStartStillClosesTheDescriptorItWasGiven() {
        val channel = channelOf(Corpus.file(LOCKED))
        val missing = PdfMemory(File(scratch, "absent"), Long.MAX_VALUE, TestLimits.NO_WORKING_CEILING, mainMemoryBytes = 0)

        assertThrows(IOException::class.java) { DocumentOpener.probe(channel, null, missing) {} }

        assertThat(channel.isOpen).isFalse()
    }

    @Test
    fun aDescriptorThatFailsIsAnInputFailureNeverARefusal() {
        val channel = channelOf(Corpus.file(LOCKED))

        assertThrows(InputReadException::class.java) {
            DocumentOpener.probe(channel, Password(USER), onDisk) { channel.close() }
        }

        assertThat(scratch.list()).isEmpty()
    }

    private fun channelOf(file: File): FileChannel = RandomAccessFile(file, "r").channel

    /** Ce que dit la sonde de [name] avec [password] ; le descripteur est fermé, les fichiers de travail retirés. */
    private fun probed(name: String, password: Password?): EncryptionProbe {
        val channel = channelOf(Corpus.file(name))
        val probe = DocumentOpener.probe(channel, password, onDisk) {}
        assertWithMessage("$name : fermé").that(channel.isOpen).isFalse()
        assertWithMessage("$name : fichiers de travail").that(scratch.list()).isEmpty()
        return probe
    }

    private companion object {
        const val WRONG = "pas-le-bon"
        const val ASCII = 0x7F
        const val OWNER = "proprietaire"
        const val USER = "motdepasse"

        /** Un chiffré du corpus aux mots de passe [USER] et [OWNER]. */
        const val LOCKED = "chiffre-aes-128.pdf"
    }
}
