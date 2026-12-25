package com.pdftech.pdf_tech.engine.document

import android.system.ErrnoException
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.ExpectedEncryption.Companion.PUBLIC_KEY
import com.pdftech.pdf_tech.engine.document.ExpectedEncryption.Companion.STANDARD
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.write.Ballast
import com.pdftech.pdf_tech.engine.write.onEmulator
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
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

    /**
     * Les fichiers que les tests changent ou remplissent, hors du cache : Android le vide quand le disque se remplit, ce
     * que font les tests de la place ([Ballast]).
     */
    private val owned = File(context.noBackupFilesDir, "document-opener")

    /** Les fichiers de travail de PdfBox, hors du cache comme les espaces de travail de l'appli. */
    private val scratch = File(owned, "scratch")

    /** Tout en fichiers de travail : leur ménage se voit. */
    private val onDisk = PdfMemory(scratch, UNBOUNDED, TestLimits.NO_WORKING_CEILING, mainMemoryBytes = 0)

    /** Des fichiers de travail existent à cet instant : une vérification de leur ménage n'est pas vide. */
    private val scratchInUse: Boolean get() = scratch.list()!!.isNotEmpty()

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        owned.deleteRecursively()
        scratch.mkdirs()
    }

    /** Le disque rendu, quoi qu'il soit arrivé au test. */
    @After
    fun tearDown() {
        owned.deleteRecursively()
    }

    @Test
    fun everySoundFileOpensWithTheFactsItsProducerReadBack() = assertSoundFilesOpen(checkpoint = {})

    /**
     * De même quand la table des noms de PdfBox se vide pendant l'ouverture, à chaque point d'annulation : une tâche
     * d'outil la vide sous l'analyse d'une session (D-062, C.3.2).
     */
    @Test
    fun everySoundFileOpensTheSameWhilePdfBoxForgetsItsNames() {
        var forgotten = 0
        assertSoundFilesOpen(checkpoint = { PdfBoxCaches.clear().also { forgotten++ } })
        assertThat(forgotten).isAtLeast(Corpus.facts.size)
    }

    /** Chaque fichier sain du corpus, ouvert sous [checkpoint], a les faits que son producteur a relus. */
    private fun assertSoundFilesOpen(checkpoint: () -> Unit) {
        val sound = Corpus.facts.filterValues { !it.damaged && (it.encryption == null || it.encryption.filter == STANDARD) }
        assertCovers(sound.values)

        for ((name, expected) in sound) {
            val password = expected.encryption?.user?.takeIf { it.isNotEmpty() }?.let(::Password)
            opened(name, password, checkpoint).use { document ->
                val facts = document.facts
                val signatures = facts.signatures
                assertWithMessage("$name : pages").that(facts.pages).isEqualTo(expected.pages)
                assertWithMessage("$name : signatures").that(signatures.signatures).isEqualTo(expected.signatures)
                assertWithMessage("$name : certification").that(signatures.certification).isEqualTo(expected.certification)
                assertWithMessage("$name : verrou de signature")
                    .that(signatures.signatureLock).isEqualTo(expected.signatureLock)
                assertWithMessage("$name : verrous")
                    .that(signatures.locks).containsExactlyElementsIn(expected.locks!!.map(::lockOf))
                assertWithMessage("$name : droits d'usage").that(signatures.usageRights).isEqualTo(expected.usageRights)
                assertWithMessage("$name : ajouts seulement").that(signatures.appendOnly).isEqualTo(expected.appendOnly)
                // « Signé » (R-15, D-056) : un champ signé ou une certification ; « ajouts seulement » seul n'en est pas.
                val signed = expected.signatures!! > 0 || expected.certification != null
                assertWithMessage("$name : signé").that(signatures.signed).isEqualTo(signed)
                assertWithMessage("$name : structure").that(facts.structureSound).isEqualTo(expected.structureSound)
                assertEncryption(name, facts.encryption, expected.encryption)
            }
        }
    }

    @Test
    fun anEncryptedFileOpenedByItsOwnerGivesEveryRightAndItsUserPasswordWhereTheNormKeepsIt() {
        val encrypted = Corpus.standardEncrypted
        // Les branches de la règle : /O qui contient le mot de passe utilisateur (R2 à R4), certain s'il fait au plus
        // 30 octets, les empreintes de R5 et R6, où un mot de passe utilisateur non vide et distinct ne se retrouve
        // pas, et le mot de passe partagé.
        assertThat(encrypted.values.any { it.revision!! <= LAST_RC4_REVISION && it.userCertainInOwnerKey }).isTrue()
        assertThat(encrypted.values.any { it.revision!! <= LAST_RC4_REVISION && !it.userCertainInOwnerKey }).isTrue()
        assertThat(encrypted.values.any { it.revision!! > LAST_RC4_REVISION && it.user!!.isNotEmpty() }).isTrue()
        assertThat(encrypted.values.any { it.revision!! > LAST_RC4_REVISION && it.user == it.owner }).isTrue()
        // Retrouvés, mais qu'un rechiffrement ne garderait pas (D-057) : un propriétaire vide, une tabulation.
        assertThat(encrypted.values.any { it.owner == "" && it.user!!.isNotEmpty() }).isTrue()
        assertThat(encrypted.values.any { it.reencryptable == false && it.owner!!.isNotEmpty() }).isTrue()

        for ((name, expected) in encrypted) {
            opened(name, Password(expected.owner!!)).use { document ->
                val read = checkNotNull(document.facts.encryption) { name }
                val user = expected.user!!
                val recoverable = when {
                    expected.revision!! <= LAST_RC4_REVISION -> expected.userCertainInOwnerKey
                    else -> user.isEmpty() || user == expected.owner
                }
                assertWithMessage("$name : propriétaire").that(read.openedAsOwner).isTrue()
                assertWithMessage("$name : droits").that(read.rights).isEqualTo(Rights.ALL)
                assertWithMessage("$name : mot de passe utilisateur")
                    .that(read.userPassword).isEqualTo(if (recoverable) Password(user) else null)
                assertWithMessage("$name : rechiffrable")
                    .that(read.canReencrypt).isEqualTo(recoverable && expected.reencryptable!!)
            }
        }
    }

    @Test
    fun anEncryptedFileAsksForItsPasswordThenSaysAWrongOneIsWrong() {
        // Un propriétaire vide ouvre sans mot de passe : seul le non-vide verrouille.
        val locked = Corpus.standardEncrypted.filterValues { it.user!!.isNotEmpty() && it.owner!!.isNotEmpty() }
        assertThat(locked.values.any { it.revision!! > LAST_RC4_REVISION }).isTrue()

        for (name in locked.keys) {
            assertWithMessage(name).that(refusal(name, null)).isEqualTo(Refusal.PasswordRequired)
            assertWithMessage(name).that(refusal(name, Password("pas-le-bon"))).isEqualTo(Refusal.WrongPassword)
            // Une tabulation, que SASLprep refuse : en R6, PdfBox ne peut pas même l'essayer, et un producteur conforme
            // ne l'aurait pas acceptée, ce n'est pas le mot de passe du fichier ; avant, il l'essaie, et elle est fausse.
            assertWithMessage(name).that(refusal(name, Password("pas\tle-bon"))).isEqualTo(Refusal.WrongPassword)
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
    fun aFileEncryptedByAnUnknownHandlerIsRefusedAsSuch() {
        val unknown = Corpus.facts.filterValues { it.encryption?.filter !in setOf(null, STANDARD, PUBLIC_KEY) }.keys
        assertThat(unknown).isNotEmpty()

        for (name in unknown) {
            assertWithMessage(name).that(refusal(name, null)).isEqualTo(Refusal.UnknownEncryption)
            assertWithMessage(name).that(refusal(name, Password("un-mot-de-passe"))).isEqualTo(Refusal.UnknownEncryption)
        }
    }

    @Test
    fun noDamagedFileLetsAnExceptionOut() {
        val damaged = Corpus.facts.filterValues { it.damaged }
        var repaired = 0

        for ((name, expected) in damaged) {
            val (opening, channel) = open(name, null)
            if (isRepairedOpening(name, expected, opening)) repaired++
            assertWithMessage("$name : fermé").that(channel.isOpen).isFalse()
        }
        assertWithMessage("un fichier abîmé que PdfBox ouvre en le réparant").that(repaired).isGreaterThan(0)

        // Avec son mot de passe non plus, un chiffré abîmé ne s'ouvre pas comme en clair ; et ce mot de passe, le bon,
        // ne lui est pas dit faux.
        val encrypted = damaged.filterValues { it.encrypted }
        assertThat(encrypted).isNotEmpty()
        for ((name, expected) in encrypted) {
            assertWithMessage(name).that(refusal(name, Password(expected.user!!))).isEqualTo(Refusal.Unreadable)
        }
    }

    /**
     * Ce que donne un fichier abîmé ; vrai si PdfBox l'a ouvert en le réparant. Il répare sans le dire ce qu'il peut :
     * ce qu'il ouvre ainsi dit si sa structure est à réparer, et n'est jamais un chiffré privé de son chiffrement. Un
     * refus est « illisible », ou, pour un chiffré, la demande de son mot de passe.
     */
    private fun isRepairedOpening(name: String, expected: FileFacts, opening: Opening): Boolean = when (opening) {
        is Opening.Opened -> opening.document.use { document ->
            assertWithMessage("$name : chiffré, ouvert sans son chiffrement").that(expected.encrypted).isFalse()
            assertWithMessage("$name : structure").that(document.facts.structureSound).isEqualTo(expected.structureSound)
            !document.facts.structureSound
        }
        is Opening.Refused -> {
            val allowed = if (expected.encrypted) setOf(Refusal.Unreadable, Refusal.PasswordRequired) else setOf(Refusal.Unreadable)
            assertWithMessage(name).that(opening.reason).isIn(allowed)
            false
        }
    }

    @Test
    fun anOpenedDocumentClosesWithItsDescriptorAndItsScratchFiles() {
        val (opening, channel) = open("texte-latin.pdf", null, onDisk)
        val document = (opening as Opening.Opened).document
        assertThat(scratchInUse).isTrue()

        document.close()

        assertThat(document.document.document.isClosed).isTrue()
        assertThat(channel.isOpen).isFalse()
        assertThat(scratch.list()).isEmpty()
    }

    @Test
    fun aFileRefusedAfterItsAnalysisIsClosedWithItsScratchFiles() {
        // PdfBox l'analyse en entier, ses flux dans les fichiers de travail ; ses faits ne se lisent pas ensuite.
        val channel = channel("limites/champ-kids-pas-un-tableau.pdf")
        var sawScratch = false

        val opening = DocumentOpener.open(channel, null, onDisk) { sawScratch = sawScratch || scratchInUse }

        assertThat(sawScratch).isTrue()
        assertThat((opening as? Opening.Refused)?.reason).isEqualTo(Refusal.Unreadable)
        assertThat(channel.isOpen).isFalse()
        assertThat(scratch.list()).isEmpty()
    }

    @Test
    fun anOpeningThatCannotStartStillClosesTheDescriptorItWasGiven() {
        val channel = channel("texte-latin.pdf")
        val missing = PdfMemory(File(scratch, "absent"), UNBOUNDED, TestLimits.NO_WORKING_CEILING, mainMemoryBytes = 0)

        assertThrows(IOException::class.java) { DocumentOpener.open(channel, null, missing) {} }

        assertThat(channel.isOpen).isFalse()
    }

    @Test
    fun aFileShortenedBeforeItsFactsAreReadIsRefusedAsUnreadable() {
        // PdfBox 2.0 analyse tout le document d'un coup ; le contrôle de structure relit ensuite le fichier. Le
        // fichier est raccourci à la première lecture de ce contrôle : celle-ci échoue, et avec elle les faits.
        val file = File(owned, "raccourci.pdf").apply { writeBytes(Corpus.file("texte-latin.pdf").readBytes()) }
        val channel = RandomAccessFile(file, "r").channel
        var shortened = false
        var sawScratch = false
        val shorten = {
            sawScratch = sawScratch || scratchInUse
            if (!shortened && Throwable().stackTrace.any { it.className == ChannelBytes::class.java.name }) {
                RandomAccessFile(file, "rw").use { it.setLength(SHORTENED_LENGTH) }
                shortened = true
            }
        }

        val opening = DocumentOpener.open(channel, null, onDisk, shorten)

        assertThat(shortened).isTrue()
        assertThat(sawScratch).isTrue()
        assertThat((opening as? Opening.Refused)?.reason).isEqualTo(Refusal.Unreadable)
        assertThat(channel.isOpen).isFalse()
        assertThat(scratch.list()).isEmpty()
    }

    @Test
    fun aDescriptorThatFailsIsAnInputFailureNeverARefusalOfTheDocument() {
        // Le descripteur cesse de se lire (fermé, comme un support retiré) pendant l'analyse de PdfBox, qui rattrape
        // les IOException pour réparer, puis pendant la lecture des faits, qui en ferait un refus : dans les deux, des
        // fichiers de travail existent déjà, et l'erreur sort telle quelle.
        for (reader in listOf(ChannelRandomAccess::class.java, ChannelBytes::class.java)) {
            val channel = channel("long-250p.pdf")
            var failed = false
            val failing = {
                if (!failed && scratchInUse && Throwable().stackTrace.any { it.className == reader.name }) {
                    channel.close()
                    failed = true
                }
            }

            assertThrows(InputReadException::class.java) { DocumentOpener.open(channel, null, onDisk, failing) }

            assertWithMessage(reader.simpleName).that(failed).isTrue()
            assertWithMessage(reader.simpleName).that(scratch.list()).isEmpty()
        }
    }

    @Test
    fun anOpeningCancelledByItsCheckpointClosesEverythingAndLetsTheCancellationOut() {
        val channel = channel("long-250p.pdf")
        var cancelled = false

        // Annulée dès que des fichiers de travail existent ; elle le reste, comme une tâche (JobScope).
        assertThrows(JobCancelledException::class.java) {
            DocumentOpener.open(channel, null, onDisk) {
                if (cancelled || scratchInUse) {
                    cancelled = true
                    throw JobCancelledException()
                }
            }
        }

        assertThat(cancelled).isTrue()
        assertThat(channel.isOpen).isFalse()
        assertThat(scratch.list()).isEmpty()
    }

    /**
     * Le disque se remplit pendant l'analyse, PdfBox débordant dans ses fichiers de travail : un disque plein
     * ([DiskFullException]), qui porte l'`errno` de l'écriture refusée, jamais un refus du document ; tout est fermé.
     * Sous un plafond du document qui borne avant la place aussi (D-060, décision 4) : le disque plein passe d'abord.
     *
     * Le document porte un flux de [LARGE_STREAM_BYTES], que PdfBox recopie dans ses fichiers de travail après le
     * remplissage, une page de 4 Kio à chaque page lue ; et le lest reprend à chaque point de contrôle la place
     * qu'Android rend ([Ballast.keepFull]). Un document qui n'y écrit qu'une page ou deux, comme ceux du corpus
     * (`long-250p.pdf` : deux), finit son analyse dès qu'Android rend 4 Kio avant elles (vu sur l'API 34, D-061, E5).
     */
    @Test
    fun aDiskThatFillsDuringTheAnalysisIsAFullDiskNeverARefusal() {
        assumeTrue("disque rempli sur un émulateur seulement", onEmulator())
        val document = largePdf(LARGE_STREAM_BYTES).write(File(owned, "gros-flux.pdf"))
        val underItsCeiling = PdfMemory(scratch, UNBOUNDED, Limit(LimitKind.WORKING_BYTES, GIB), mainMemoryBytes = 0)
        assertThat(underItsCeiling.ceilingBinds).isTrue()

        for (memory in listOf(onDisk, underItsCeiling)) {
            val channel = RandomAccessFile(document, "r").channel
            var filled = false

            val thrown = Ballast(context).use { ballast ->
                assertThrows(DiskFullException::class.java) {
                    DocumentOpener.open(channel, null, memory) {
                        when {
                            filled -> ballast.keepFull()
                            scratchInUse -> {
                                ballast.fill()
                                filled = true
                            }
                        }
                    }
                }
            }

            assertThat(filled).isTrue()
            val errnos = thrown.causes().filterIsInstance<ErrnoException>().map { it.errno }
            assertThat(errnos.toList()).containsAnyOf(OsConstants.ENOSPC, OsConstants.EDQUOT)
            assertThat(channel.isOpen).isFalse()
            assertThat(scratch.list()).isEmpty()
        }
    }

    /**
     * Sur un disque plein, un fichier que PdfBox ne lit pas sans avoir rien écrit (ce n'est pas un PDF) est refusé
     * comme illisible : seul un manque de place constaté fait un disque plein (D-059), pas un disque qui en manque.
     */
    @Test
    fun onAFullDiskAFileThatDoesNotParseAndWroteNothingIsRefusedAsUnreadable() {
        assumeTrue("disque rempli sur un émulateur seulement", onEmulator())
        val channel = channelOf(ascii("ceci n'est pas un PDF"))

        val opening = Ballast(context).use { ballast ->
            ballast.fill()
            DocumentOpener.open(channel, null, onDisk) {}
        }

        assertThat((opening as? Opening.Refused)?.reason).isEqualTo(Refusal.Unreadable)
        assertThat(channel.isOpen).isFalse()
    }

    /**
     * Un document que sa mémoire de travail ne contient pas (ici, aucune place hors de la mémoire) : un disque plein,
     * jamais un refus ni un document ouvert, que PdfBox ait laissé sortir l'erreur ou l'ait avalée pour réparer
     * (un flux d'objets qui ne se décode pas, des objets à `null`) ; tout est fermé.
     */
    @Test
    fun aDocumentThatOutgrowsItsCeilingIsAFullDiskNeverARefusalNorAnOpenedDocument() {
        val channel = channel("flux-objets.pdf")
        val noRoom = PdfMemory(scratch, overflowBytes = 0, TestLimits.NO_WORKING_CEILING, mainMemoryBytes = 0)

        val thrown = assertThrows(DiskFullException::class.java) { DocumentOpener.open(channel, null, noRoom) {} }

        assertThat(thrown.meansDiskFull()).isTrue()
        assertThat(channel.isOpen).isFalse()
        assertThat(scratch.list()).isEmpty()
    }

    /**
     * Une bombe de décompression sous la mémoire principale de la production (R-14), que le plafond relatif du document
     * borne bien avant elle : refusée pour ce plafond ([TooLargeException]), jamais ouverte ; tout est fermé. La bombe
     * tiendrait dans la mémoire principale : c'est parce que celle-ci est prise dans le plafond (D-060, décision 4) que
     * `MemoryUsageSetting` ne relève pas le stockage à elle. Les autres tests tournent sans mémoire principale, où rien
     * de cela ne se voit.
     */
    @Test
    fun aBombIsRefusedForItsCeilingUnderTheMainMemoryOfProduction() {
        assertThat(BOMB_BYTES.toLong()).isLessThan(PdfMemory.MAIN_MEMORY_BYTES)
        val channel = RandomAccessFile(decompressionBomb(BOMB_BYTES).write(File(owned, "bombe.pdf")), "r").channel
        val memory = PdfMemory(scratch, UNBOUNDED, Limit(LimitKind.WORKING_BYTES, BOMB_CEILING))

        val thrown = assertThrows(TooLargeException::class.java) { DocumentOpener.open(channel, null, memory) {} }

        assertThat(thrown.exceeded).isEqualTo(Refusal.TooLarge(LimitKind.WORKING_BYTES, BOMB_CEILING))
        assertThat(channel.isOpen).isFalse()
        assertThat(scratch.list()).isEmpty()
    }

    /** Sur un disque plein, un descripteur qui échoue reste une entrée qui ne se lit pas. */
    @Test
    fun onAFullDiskADescriptorThatFailsIsStillAnInputFailure() {
        assumeTrue("disque rempli sur un émulateur seulement", onEmulator())
        val channel = channel("texte-latin.pdf")

        Ballast(context).use { ballast ->
            ballast.fill()
            assertThrows(InputReadException::class.java) { DocumentOpener.open(channel, null, onDisk) { channel.close() } }
        }
    }

    private fun channel(name: String): FileChannel = RandomAccessFile(Corpus.file(name), "r").channel

    /** Un fichier de [bytes], hors du cache, que [setUp] retire au test suivant. */
    private fun channelOf(bytes: ByteArray): FileChannel =
        RandomAccessFile(File(owned, "fichier").apply { writeBytes(bytes) }, "r").channel

    private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII)

    private fun open(
        name: String,
        password: Password?,
        memory: PdfMemory = PdfMemory(scratch, UNBOUNDED, TestLimits.NO_WORKING_CEILING),
        checkpoint: () -> Unit = {},
    ): Pair<Opening, FileChannel> {
        val channel = channel(name)
        return DocumentOpener.open(channel, password, memory, checkpoint) to channel
    }

    private fun opened(name: String, password: Password?, checkpoint: () -> Unit = {}): OpenedDocument {
        val opening = open(name, password, checkpoint = checkpoint).first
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

    /**
     * En R2 à R4, `/O` porte les 32 premiers octets du mot de passe utilisateur, complétés par un remplissage : certain
     * s'il en reste au moins deux octets (EncryptionFacts.kt, `fromOwnerKey`).
     */
    private val ExpectedEncryption.userCertainInOwnerKey: Boolean
        get() = user!!.toByteArray(Charsets.ISO_8859_1).size <= CERTAIN_USER_BYTES

    private fun providers(): List<String> = Security.getProviders().map { "${it.name} ${it.javaClass.name}" }

    private fun assertEncryption(name: String, read: EncryptionFacts?, expected: ExpectedEncryption?) {
        if (expected == null) {
            assertWithMessage("$name : chiffrement").that(read).isNull()
            return
        }
        checkNotNull(read) { "$name : chiffrement non lu" }
        assertWithMessage("$name : révision").that(read.revision).isEqualTo(expected.revision)
        assertWithMessage("$name : droits utilisateur")
            .that(read.userRights.granted).isEqualTo(expected.userRights)
        // Ouvert par le mot de passe utilisateur (le vide, sans mot de passe d'ouverture) : c'est celui du
        // propriétaire quand les deux sont le même.
        val asOwner = expected.user == expected.owner
        assertWithMessage("$name : propriétaire").that(read.openedAsOwner).isEqualTo(asOwner)
        assertWithMessage("$name : mot de passe utilisateur")
            .that(read.userPassword).isEqualTo(if (asOwner) Password(expected.user!!) else null)
    }

    /** Le verrou que le moteur doit lire de ce que qpdf a relu : une action inconnue verrouille tout (R-15). */
    private fun lockOf(expected: ExpectedLock): FieldLock = when (expected.action) {
        "Include" -> FieldLock.Include(expected.fields)
        "Exclude" -> FieldLock.Exclude(expected.fields)
        else -> FieldLock.All
    }

    /** Le corpus éprouve chaque sorte de fait : sans quoi ces tests passeraient à vide. */
    private fun assertCovers(files: Collection<FileFacts>) {
        val kinds = mapOf<String, (FileFacts) -> Boolean>(
            "chiffré" to { it.encryption != null },
            "sans mot de passe d'ouverture" to { it.encryption?.user == "" },
            "au mot de passe partagé" to { it.encryption != null && it.encryption.user == it.encryption.owner },
            "signé" to { it.signatures!! > 0 },
            "certifié" to { it.certification != null },
            "certifié sans champ signé" to { it.certification != null && it.signatures == 0 },
            "à certification qui ne permet rien" to { it.certification == 1 },
            "au verrou de signature d'approbation" to { it.signatureLock != null },
            "aux champs verrouillés" to { it.locks!!.isNotEmpty() },
            "au verrou d'action inconnue" to { file -> file.locks!!.any { it.action !in setOf("Include", "Exclude") } },
            "droits d'usage seuls" to { it.usageRights!! && it.signatures == 0 && it.certification == null },
            "en ajouts seulement sans signature" to { it.appendOnly!! && it.signatures == 0 && it.certification == null },
            "structure à réparer" to { it.structureSound == false },
        )
        for ((kind, test) in kinds) assertWithMessage("le corpus a un fichier $kind").that(files.any(test)).isTrue()
    }

    private companion object {
        const val LAST_RC4_REVISION = 4
        const val CERTAIN_USER_BYTES = 30
        const val SHORTENED_LENGTH = 100L

        /** Une mémoire de travail sans plafond qui compte : ces tests ne mesurent pas la place. */
        const val UNBOUNDED = Long.MAX_VALUE

        /** Un plafond du document qui borne avant la place, et que l'analyse n'atteint pas : seul le disque l'arrête. */
        const val GIB = 1L shl 30

        /**
         * Le flux que PdfBox recopie après le remplissage : 256 pages de ses fichiers de travail, autant d'écritures qui
         * rencontrent le disque plein.
         */
        const val LARGE_STREAM_BYTES = 1 shl 20

        /** Ce que la bombe déroule : quatre fois son plafond, huit fois moins que la mémoire principale. */
        const val BOMB_BYTES = 4 * 1024 * 1024

        /** Le plafond relatif de la bombe, sous ce qu'elle déroule. */
        const val BOMB_CEILING = 1L shl 20
    }
}
