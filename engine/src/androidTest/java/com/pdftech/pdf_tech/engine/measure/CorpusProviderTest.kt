package com.pdftech.pdf_tech.engine.measure

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.document.PushedCorpus
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import kotlin.random.Random

/**
 * Le fournisseur du corpus poussé (D-061, E3.4) et les livraisons d'une entrée : chacune rend les octets du fichier,
 * le tube par un tube ; le fournisseur ne sert que le corpus poussé, et en lecture seule. Un fichier écrit pour le test
 * dans le dossier du corpus de mesure, en plusieurs morceaux de diffusion dont le dernier incomplet, et un autre à côté
 * des corpus, que le fournisseur doit refuser.
 */
internal class CorpusProviderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val external = checkNotNull(context.getExternalFilesDir(null)) { "stockage externe absent" }
    private val served = checkNotNull(PushedCorpus.fileIn(external, NAME))
    private val outside = File(external, OUTSIDE)
    private val bytes = Random(SEED).nextBytes(SIZE)

    @Before
    fun writeBothFiles() {
        served.parentFile?.mkdirs()
        served.writeBytes(bytes)
        outside.writeBytes(bytes)
    }

    @After
    fun removeBothFiles() {
        served.delete()
        outside.delete()
    }

    @Test
    fun eachDeliveryGivesTheBytesOfTheFileThePipeThroughAPipe() {
        Delivery.entries.forEach { delivery ->
            val descriptor = delivery.open(context, NAME, served)
            val pipe = OsConstants.S_ISFIFO(Os.fstat(descriptor.fileDescriptor).st_mode)
            val read = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
            assertWithMessage("$delivery livré par un tube").that(pipe).isEqualTo(delivery == Delivery.PROVIDED_PIPE)
            assertWithMessage("$delivery : ${read.size} octets sur $SIZE, les mêmes").that(read.contentEquals(bytes))
                .isTrue()
        }
    }

    @Test
    fun aNameThatLeavesThePushedCorpusIsRefusedByEachProvidedWay() {
        val escaping = "${PushedCorpus.MEASURES}../$OUTSIDE"
        // Le fichier est là et se lit : le refus vient du fournisseur, pas d'un nom qui ne mène à rien.
        Delivery.DIRECT.open(context, escaping, outside).close()
        Delivery.entries.filter { it.way != null }.forEach { delivery ->
            val failure = runCatching { delivery.open(context, escaping, outside).close() }.exceptionOrNull()
            assertWithMessage("$delivery de $escaping").that(failure).isInstanceOf(FileNotFoundException::class.java)
        }
    }

    @Test
    fun onlyReadingIsServed() {
        val served = Delivery.entries.mapNotNull(Delivery::way).flatMap { way ->
            WRITING_MODES.filterNot { mode -> failureOf(way, mode) is FileNotFoundException }.map { "$way en « $it »" }
        }
        assertWithMessage("écritures servies").that(served).isEmpty()
    }

    @Test
    fun anUnknownWayIsRefused() {
        assertThat(failureOf("inconnue", "r")).isInstanceOf(FileNotFoundException::class.java)
    }

    /** Ce qu'ouvrir [NAME] par [way] en [mode] lève chez le client ; nul s'il est servi. */
    private fun failureOf(way: String, mode: String): Throwable? = runCatching {
        context.contentResolver.openFileDescriptor(CorpusProvider.uri(context, way, NAME), mode)?.close()
    }.exceptionOrNull()

    private companion object {
        const val NAME = "${PushedCorpus.MEASURES}essai-du-fournisseur.bin"
        const val OUTSIDE = "hors-des-corpus.bin"

        /** Trois morceaux de diffusion (64 Kio) et un quatrième incomplet. */
        const val SIZE = 3 * 64 * 1024 + 123
        const val SEED = 34
        val WRITING_MODES = listOf("w", "wa", "rw", "rwt")
    }
}
