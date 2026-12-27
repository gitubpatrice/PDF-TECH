package com.pdftech.pdf_tech.data.files

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

/** Les noms de fichiers (D-063, C3 et E1) : ce qu'un fournisseur peut envoyer de pire, et ce que l'utilisateur lit. */
class FileNamesTest {
    @Test
    fun `an ordinary name is kept as it is`() {
        assertThat(FileNames.safe("Relevé d'été n° 3.pdf")).isEqualTo("Relevé d'été n° 3.pdf")
        assertThat(FileNames.safe("契約書.pdf")).isEqualTo("契約書.pdf")
    }

    @Test
    fun `a name never leaves its folder`() {
        assertThat(FileNames.safe("../../databases/secret.pdf")).isEqualTo("_.._databases_secret.pdf")
        assertThat(FileNames.safe("..")).isNull()
        assertThat(FileNames.safe("12/2026.pdf")).isEqualTo("12_2026.pdf")
    }

    /** « Facture\u202Efdp.exe » s'affiche « Facture exe.pdf » : le caractère qui renverse le sens d'écriture part. */
    @Test
    fun `what cannot be seen is removed, what joins letters is kept`() {
        assertThat(FileNames.safe("Facture\u202Efdp.exe")).isEqualTo("Facturefdp.exe")
        assertThat(FileNames.safe("a\u0000b\nc\uD800.pdf")).isEqualTo("abc.pdf")
        assertThat(FileNames.safe("می\u200Cخواهم.pdf")).isEqualTo("می\u200Cخواهم.pdf")
    }

    @Test
    fun `leading dots and trailing dots or spaces go, an empty name is none`() {
        assertThat(FileNames.safe(" .caché.pdf . ")).isEqualTo("caché.pdf")
        assertThat(FileNames.safe("\u200E ")).isNull()
    }

    /** Coupé en octets, jamais au milieu d'un caractère, et l'extension reste. */
    @Test
    fun `a long name is cut between two characters and keeps its extension`() {
        val cut = checkNotNull(FileNames.safe("😀".repeat(100) + ".pdf"))

        assertThat(cut).isEqualTo("😀".repeat((FileNames.MAX_BYTES - 4) / 4) + ".pdf")
        assertThat(cut.toByteArray().size).isAtMost(FileNames.MAX_BYTES)
    }

    @Test
    fun `an output carries the name of its input`() {
        assertThat(FileNames.output("Contrat v1.2.PDF", "pivoté")).isEqualTo("Contrat v1.2 – pivoté.pdf")
        assertThat(FileNames.output(null, "pivoté")).isEqualTo("pivoté.pdf")
        assertThat(FileNames.output(".pdf", "pivoté")).isEqualTo("pdf – pivoté.pdf")
        assertThat(FileNames.output("é".repeat(300), "pivoté").toByteArray().size).isAtMost(FileNames.MAX_BYTES)
    }

    @Test
    fun `a name that is taken gets the numbers MediaStore gives, then the date`() {
        val names = FileNames.candidates("Contrat.pdf", LocalDateTime.of(2026, 12, 26, 17, 5, 3)).toList()

        assertThat(names).hasSize(33)
        assertThat(names.take(3)).containsExactly("Contrat.pdf", "Contrat (1).pdf", "Contrat (2).pdf").inOrder()
        assertThat(names[31]).isEqualTo("Contrat (31).pdf")
        assertThat(names.last()).isEqualTo("Contrat 2026-12-26 17-05-03.pdf")
    }

    /** « v1.2 » n'a pas d'extension : le numéro ne se glisse pas au milieu d'une version. */
    @Test
    fun `what follows the last dot is an extension only when it looks like one`() {
        val now = LocalDateTime.of(2026, 12, 26, 17, 5, 3)

        assertThat(FileNames.candidates("Notes de M. Martin", now).elementAt(1)).isEqualTo("Notes de M. Martin (1)")
    }
}
