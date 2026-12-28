package com.pdftech.pdf_tech.data.legacy

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Instant

/** Les documents de la 1.x, trouvés, comptés et effacés là où elle les laissait (D-065, C et D). */
class LegacyFoldersTest {
    @TempDir
    lateinit var root: File

    private val folders
        get() = LegacyFolders({ listOf(File(root, "app_flutter"), File(root, "output")) }, File(root, "files/legacy"))

    @Test
    fun `every document is shown, the latest first`() {
        file("app_flutter/fusion_1764856931123.pdf", day = 1)
        file("app_flutter/saf_imports/contrat.pdf", day = 3)
        file("app_flutter/scan_ocr_1764856931123.txt", day = 2)
        file("files/legacy/file_picker/1764856931123/annoté.pdf", day = 4)
        file("output/document_1764856931123.pdf", day = 5)

        val documents = folders.documents()

        assertThat(documents.map(LegacyDocument::name))
            .containsExactly(
                "document_1764856931123.pdf",
                "annoté.pdf",
                "contrat.pdf",
                "scan_ocr_1764856931123.txt",
                "fusion_1764856931123.pdf",
            ).inOrder()
        assertThat(documents.first().sizeBytes).isEqualTo(BYTES)
        assertThat(documents.first().writtenAt).isEqualTo(day(5))
        assertThat(documents.none(LegacyDocument::isDecrypted)).isTrue()
    }

    /** Une liste de ce qu'on attend les ferait taire. */
    @Test
    fun `what nobody expected is shown too`() {
        file("app_flutter/ancien/dossier/plan.dwg")
        file("app_flutter/sans-extension")

        assertThat(folders.documents().map(LegacyDocument::name)).containsExactly("plan.dwg", "sans-extension")
    }

    @Test
    fun `a folder of images is one document`() {
        file("app_flutter/plan_images_1764856931123/page_1.png", day = 1)
        file("app_flutter/plan_images_1764856931123/page_2.png", day = 2)
        file("app_flutter/images_extraites_1764856931123/image_1.jpg", day = 3)
        file("app_flutter/images_1764856931123.pdf", day = 4)

        val (pdf, extracted, exported) = folders.documents()

        assertThat(pdf.name).isEqualTo("images_1764856931123.pdf")
        assertThat(extracted.name).isEqualTo("images_extraites_1764856931123")
        assertThat(exported.sizeBytes).isEqualTo(2 * BYTES)
        assertThat(exported.writtenAt).isEqualTo(day(2))
        assertThat(exported.files.map(File::getName)).containsExactly("page_1.png", "page_2.png").inOrder()
    }

    @Test
    fun `what is no document is not shown`() {
        file("app_flutter/tessdata/fra.traineddata")
        file("app_flutter/decrypted/secret_1764856931123.pdf")
        file("app_flutter/fusion.pdf.tmp")
        file("files/legacy/incoming/1764856931123/copie.tmp")
        File(root, "app_flutter/vide").mkdirs()

        assertThat(folders.documents()).isEmpty()
    }

    @Test
    fun `without the old folders, there is nothing`() {
        assertThat(folders.documents()).isEmpty()

        folders.eraseDecrypted()
        folders.eraseUseless()

        assertThat(root.list()).isEmpty()
    }

    /** Seul un nom que « Déchiffrer » donnait l'est, et ce qu'un autre outil en a tiré : cela ne sort pas avec les autres. */
    @Test
    fun `a decrypted document is told from the others`() {
        file("app_flutter/dechiffre_1764856931123.pdf")
        file("app_flutter/dechiffre_moi.pdf")
        file("app_flutter/relevé déchiffré.pdf")
        file("app_flutter/relevé_déchiffré_1764856931123.pdf")
        file("app_flutter/relevé_déchiffré_1764856931123_ocr_1764856931200.txt")
        file("app_flutter/dechiffre_1764856931123_compresse.pdf")
        file("app_flutter/dechiffre_1764856931123_images_1764856931200/page_1.png")

        assertThat(folders.documents().filter(LegacyDocument::isDecrypted).map(LegacyDocument::name))
            .containsExactly(
                "dechiffre_1764856931123.pdf",
                "dechiffre_1764856931123_compresse.pdf",
                "dechiffre_1764856931123_images_1764856931200",
                "relevé_déchiffré_1764856931123.pdf",
                "relevé_déchiffré_1764856931123_ocr_1764856931200.txt",
            )
    }

    @Test
    fun `erasing a document leaves the others, and no empty folder`() {
        file("files/legacy/file_picker/1/a.pdf")
        file("files/legacy/file_picker/2/a.pdf")
        file("app_flutter/images_extraites_3/image_1.png")
        file("output/annoté_4.pdf")

        val (first, second) = folders.documents().filter { it.name == "a.pdf" }.sortedBy(LegacyDocument::id)
        assertThat(folders.erase(first)).isTrue()
        assertThat(File(root, "files/legacy/file_picker").list()).asList().containsExactly("2")

        assertThat(folders.erase(second)).isTrue()
        assertThat(folders.documents().map(folders::erase)).containsExactly(true, true)
        assertThat(File(root, "files/legacy").list()).isEmpty()
        assertThat(File(root, "app_flutter").list()).isEmpty()
        assertThat(File(root, "output").list()).isEmpty()
    }

    @Test
    fun `the useless goes, and nothing else`() {
        file("app_flutter/tessdata/fra.traineddata")
        file("app_flutter/fusion.pdf.tmp")
        file("app_flutter/fusion.pdf")
        file("app_flutter/decrypted/secret.pdf")
        file("files/legacy/incoming/1/reçu.pdf")
        file("output/annoté.pdf.tmp")

        folders.eraseUseless()
        assertThat(left()).containsExactly(
            "app_flutter/fusion.pdf",
            "app_flutter/decrypted/secret.pdf",
            "files/legacy/incoming/1/reçu.pdf",
        )

        folders.eraseDecrypted()
        assertThat(left()).containsExactly("app_flutter/fusion.pdf", "files/legacy/incoming/1/reçu.pdf")
    }

    private fun file(path: String, day: Int = 1) {
        val file = File(root, path)
        file.parentFile!!.mkdirs()
        file.writeText("contenu")
        file.setLastModified(day(day).toEpochMilli())
    }

    private fun left() =
        root.walkTopDown().filter(File::isFile).map { it.relativeTo(root).invariantSeparatorsPath }.toList()

    private companion object {
        const val BYTES = 7L

        fun day(day: Int): Instant = Instant.parse("2026-12-0${day}T10:00:00Z")
    }
}
