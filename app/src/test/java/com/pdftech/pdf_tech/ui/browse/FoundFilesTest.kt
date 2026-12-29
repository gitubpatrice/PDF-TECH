package com.pdftech.pdf_tech.ui.browse

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.browse.FoundDocument
import com.pdftech.pdf_tech.data.browse.FoundFolder
import com.pdftech.pdf_tech.data.browse.Place
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Locale

class FoundFilesTest {
    private val before = Locale.getDefault()

    @BeforeEach
    fun `speak French`() = Locale.setDefault(Locale.FRANCE)

    @AfterEach
    fun `speak as before`() = Locale.setDefault(before)

    /** Comme un dictionnaire : ni la casse, ni un accent n'envoient un nom à la fin. */
    @Test
    fun `names follow the alphabet of the reader`() {
        val names = listOf("Zoo.pdf", "été.pdf", "Fin.pdf", "devis.pdf")

        assertThat(names.map { document(it) }.shown("", FileOrder.Name).map { it.info.name })
            .containsExactly("devis.pdf", "été.pdf", "Fin.pdf", "Zoo.pdf").inOrder()
        assertThat(names.map { FoundFolder(Place.Disk("/$it"), it) }.shown("").map(FoundFolder::name))
            .containsExactly("devis.pdf", "été.pdf", "Fin.pdf", "Zoo.pdf").inOrder()
    }

    @Test
    fun `the newest comes first, and an unknown date last`() {
        val undated = document("a.pdf", at = null)
        val old = document("b.pdf", at = Instant.EPOCH)
        val new = document("c.pdf", at = Instant.EPOCH.plusSeconds(1))

        assertThat(listOf(undated, old, new).shown("", FileOrder.Newest)).containsExactly(new, old, undated).inOrder()
    }

    @Test
    fun `a search keeps the names that hold it`() {
        val found = listOf(document("Relevé.pdf"), document("Contrat.pdf"), document(name = null))
        val folders = listOf(FoundFolder(Place.Volumes, "Reçus"), FoundFolder(Place.Phone, "Photos"))

        assertThat(found.shown("releve", FileOrder.Name)).containsExactly(found[0])
        assertThat(found.shown(" ", FileOrder.Name)).hasSize(found.size)
        assertThat(folders.shown("RECU")).containsExactly(folders[0])
    }

    private fun document(name: String?, at: Instant? = Instant.EPOCH) =
        FoundDocument(DocumentRef.Local("/$name"), DocumentInfo(name, size = 1), at)
}
