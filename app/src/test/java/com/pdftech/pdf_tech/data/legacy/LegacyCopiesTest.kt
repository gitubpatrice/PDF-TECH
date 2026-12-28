package com.pdftech.pdf_tech.data.legacy

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant

/** Les copies de la 1.x, mises à l'abri du cache ; les dates sont celles relevées sur une vraie 1.13.7 (D-065, B5 et B6). */
class LegacyCopiesTest {
    @TempDir
    lateinit var root: File

    private val cache get() = File(root, "cache")
    private val home get() = File(root, "files/legacy")
    private val copies get() = LegacyCopies(cache, home, sharedStorage = File("/storage/emulated/0"))

    @Test
    fun `an untouched copy stays, a saved one is sheltered under the same path`() {
        val read = copy("file_picker/1798471662563/lu.pdf", sinceFolder = Duration.ofMillis(8))
        val saved = copy("file_picker/1798471579032/annoté.pdf", sinceFolder = Duration.ofMillis(-4))
        val received = copy("incoming/1798471481606/reçu.pdf", sinceFolder = Duration.ofMillis(-8))

        copies.shelterModified()

        assertThat(read.exists()).isTrue()
        assertThat(saved.exists()).isFalse()
        assertThat(received.exists()).isFalse()
        assertThat(sheltered()).containsExactly("file_picker/1798471579032/annoté.pdf", "incoming/1798471481606/reçu.pdf")
        assertThat(File(home, "incoming/1798471481606/reçu.pdf").readText()).isEqualTo("incoming/1798471481606/reçu.pdf")
    }

    /** Android 8 date à 10 ms près : une copie et son enregistrement y portent souvent la date de leur dossier. */
    @Test
    fun `a copy that may be modified is taken for modified`() {
        copy("file_picker/1/dates-égales.pdf", sinceFolder = Duration.ZERO)
        // Jusqu'à la 1.11, l'enregistrement écrivait sur place : le dossier garde sa date.
        copy("file_picker/2/sur-place.pdf", sinceFolder = Duration.ofSeconds(40))
        copy("file_picker/sans-dossier.pdf", sinceFolder = Duration.ofSeconds(-1))

        copies.shelterModified()

        assertThat(sheltered())
            .containsExactly("file_picker/1/dates-égales.pdf", "file_picker/2/sur-place.pdf", "file_picker/sans-dossier.pdf")
    }

    @Test
    fun `an unfinished save is left behind`() {
        copy("file_picker/1/a.pdf.tmp", sinceFolder = Duration.ZERO)

        copies.shelterModified()

        assertThat(sheltered()).isEmpty()
    }

    @Test
    fun `without any copy, nothing is created`() {
        copies.shelterModified()

        assertThat(home.exists()).isFalse()
    }

    @Test
    fun `a recent copy is sheltered and found there, again and again`() {
        val first = copy("file_picker/1/facture.pdf", sinceFolder = Duration.ofMillis(5))
        val second = copy("file_picker/2/facture.pdf", sinceFolder = Duration.ofMillis(5))

        repeat(2) {
            assertThat(copies.locate(first.path)).isEqualTo(File(home, "file_picker/1/facture.pdf").path)
            assertThat(copies.locate(second.path)).isEqualTo(File(home, "file_picker/2/facture.pdf").path)
        }

        assertThat(sheltered()).containsExactly("file_picker/1/facture.pdf", "file_picker/2/facture.pdf")
        assertThat(File(home, "file_picker/2/facture.pdf").readText()).isEqualTo("file_picker/2/facture.pdf")
    }

    @Test
    fun `what is already sheltered is never replaced`() {
        val copy = copy("file_picker/1/a.pdf", sinceFolder = Duration.ZERO)
        val kept = File(home, "file_picker/1/a.pdf").apply { parentFile!!.mkdirs() }.apply { writeText("déjà là") }

        copies.shelterModified()

        assertThat(copies.locate(copy.path)).isEqualTo(kept.path)
        assertThat(kept.readText()).isEqualTo("déjà là")
        assertThat(copy.exists()).isTrue()
    }

    @Test
    fun `any other path stays what it is, but sdcard`() {
        val vanished = File(cache, "file_picker/9/disparu.pdf").path
        val document = File(root, "app_flutter/fusion.pdf").path
        // Une remontée ne fait pas sortir du dossier des copies.
        val outside = File(cache, "file_picker/../secret")
        // Écrit par son vrai chemin : Linux ne remonte pas d'un dossier absent, Windows si.
        File(cache, "file_picker").mkdirs()
        File(cache, "secret").writeText("reste")

        assertThat(copies.locate(vanished)).isEqualTo(vanished)
        assertThat(copies.locate(document)).isEqualTo(document)
        assertThat(copies.locate(outside.path)).isEqualTo(outside.path)
        assertThat(copies.locate("/sdcard/Download/été.pdf")).isEqualTo(File("/storage/emulated/0/Download/été.pdf").path)
        assertThat(home.exists()).isFalse()
    }

    /** Un déplacement impossible se dit : la reprise ne doit pas noter une copie restée au cache. */
    @Test
    fun `a copy that cannot be sheltered is not passed over`() {
        val copy = copy("file_picker/1/a.pdf", sinceFolder = Duration.ZERO)
        home.parentFile!!.mkdirs()
        home.writeText("un fichier à la place du dossier")

        assertThrows<IOException> { copies.shelterModified() }
        assertThrows<IOException> { copies.locate(copy.path) }

        assertThat(copy.exists()).isTrue()
    }

    /** Une copie écrite [sinceFolder] après son dossier. Son contenu est son chemin. */
    private fun copy(path: String, sinceFolder: Duration): File {
        val copy = File(cache, path)
        copy.parentFile!!.mkdirs()
        copy.writeText(path)
        Files.setLastModifiedTime(copy.toPath(), FileTime.from(CHOSEN + sinceFolder))
        Files.setLastModifiedTime(copy.parentFile!!.toPath(), FileTime.from(CHOSEN))
        return copy
    }

    private fun sheltered() =
        home.walkTopDown().filter(File::isFile).map { it.relativeTo(home).invariantSeparatorsPath }.toList()

    private companion object {
        val CHOSEN: Instant = Instant.parse("2026-12-28T15:26:19.032Z")
    }
}
