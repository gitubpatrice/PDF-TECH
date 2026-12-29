package com.pdftech.pdf_tech.data.files

import android.content.Context
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.giveBackAllAccess
import org.junit.After
import org.junit.Before
import org.junit.Test

/** Les permissions durables, celles qu'Android tient vraiment, selon qui les veut encore (D-066, C3). */
class DocumentAccessTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val documents = FickleDocuments(context.contentResolver)
    private val access = DocumentAccess(context).apply { keep(emptyList()) }

    @Before
    fun prepare() = documents.clear()

    @After
    fun clean() {
        documents.clear()
        giveBackAllAccess(context)
    }

    @Test
    fun anAccessLastsUntilNobodyHoldsIt() {
        val document = documents.document("a.pdf")

        access.hold(document)
        access.hold(document)
        access.letGo(document)
        assertThat(granted()).containsExactly(document)
        assertThat(access.durableAmong(listOf(document))).containsExactly(document)

        access.letGo(document)
        assertThat(granted()).isEmpty()
    }

    /** Une sortie enregistrée, notée dans les récents avant que la publication ne la lâche. */
    @Test
    fun anAccessPassesFromAnOperationToARecent() {
        val document = documents.document("a.pdf")
        val recent = DocumentRef.Provider(document.toString())

        access.hold(document)
        access.keep(listOf(recent))
        access.letGo(document)
        assertThat(granted()).containsExactly(document)

        access.keep(emptyList())
        assertThat(granted()).isEmpty()
    }

    /** L'inverse : le récent retiré pendant qu'un outil lit son document. */
    @Test
    fun aRecentThatLeavesTakesNothingFromAnOperation() {
        val document = documents.document("a.pdf")
        access.hold(document)
        access.keep(listOf(DocumentRef.Provider(document.toString())))

        access.keep(emptyList())
        assertThat(granted()).containsExactly(document)

        access.letGo(document)
        assertThat(granted()).isEmpty()
    }

    /** Les documents d'un dossier choisi n'ont pas de permission à eux : c'est celle du dossier qui se tient. */
    @Test
    fun aDocumentOfAChosenFolderHoldsTheFolder() {
        val tree = documents.grantTree()
        val (first, second) = listOf("a.pdf", "b.pdf").map { DocumentsContract.buildDocumentUriUsingTree(tree, it) }

        access.hold(first)
        assertThat(access.durableAmong(listOf(first, second))).containsExactly(first, second)
        access.keep(listOf(DocumentRef.Provider(second.toString())))
        access.letGo(first)
        assertThat(granted()).containsExactly(tree)

        access.keep(emptyList())
        assertThat(granted()).isEmpty()
    }

    /** Une autre appli n'offre souvent que la lecture : elle suffit pour rouvrir. L'écriture offerte plus tard s'y ajoute. */
    @Test
    fun aReadOnlyAccessLastsToo_andGrowsWhenMoreIsOffered() {
        val document = documents.document("a.pdf", canWrite = false)

        access.hold(document)
        assertThat(access.durableAmong(listOf(document))).containsExactly(document)
        assertThat(context.contentResolver.persistedUriPermissions.single().isWritePermission).isFalse()

        documents.document("a.pdf")
        access.hold(document)
        assertThat(context.contentResolver.persistedUriPermissions.single().isWritePermission).isTrue()
    }

    /** Un document reçu avec un droit passager s'ouvre, mais ne se rouvrira pas. */
    @Test
    fun anAccessThatIsNotOfferedDoesNotLast() {
        val document = DocumentsContract.buildDocumentUri(documents.authority, "jamais-donné.pdf")

        access.hold(document)
        assertThat(access.durableAmong(listOf(document))).isEmpty()
        access.letGo(document)

        assertThat(granted()).isEmpty()
    }

    private fun granted() = context.contentResolver.persistedUriPermissions.map { it.uri }
}
