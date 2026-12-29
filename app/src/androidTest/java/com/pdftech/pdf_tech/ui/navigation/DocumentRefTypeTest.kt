package com.pdftech.pdf_tech.ui.navigation

import android.net.Uri
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.ui.common.DOCUMENT_ARGUMENT
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Un document traverse la navigation sans s'abîmer (D-067, 5) : une route est du texte, que la navigation code et décode. */
class DocumentRefTypeTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var controller: NavHostController
    private lateinit var received: SavedStateHandle

    @Before
    fun setUp() {
        compose.setContent {
            controller = rememberNavController()
            NavHost(controller, startDestination = "home") {
                screen(controller, "home") {}
                screen(controller, takingDocument("screen"), listOf(documentArgument)) {
                    received = viewModel { Receiver(createSavedStateHandle()) }.saved
                }
            }
        }
    }

    @Test
    fun aDocumentArrivesAsItLeft() {
        val names = listOf("Relevé été 😀.pdf", "100 % sûr.pdf", "a%20b%2Fc.pdf", "un+deux.pdf", "a?document=b&c#d.pdf", "{document}.pdf")
        val refs = names.map { DocumentRef.Local("/storage/emulated/0/Download/$it") } +
            names.map { DocumentRef.Provider("content://essai/tree/primary%3ADocs/document/${Uri.encode("primary:Docs/$it")}") }

        for (ref in refs) {
            compose.runOnIdle { controller.navigate(routeTo("screen", ref)) }

            assertThat(compose.runOnIdle { received.get<DocumentRef>(DOCUMENT_ARGUMENT) }).isEqualTo(ref)
        }
    }

    /** Un outil lancé du catalogue. */
    @Test
    fun aScreenWithoutADocumentReceivesNone() {
        compose.runOnIdle { controller.navigate("screen") }

        assertThat(compose.runOnIdle { received.get<DocumentRef>(DOCUMENT_ARGUMENT) }).isNull()
    }

    /** Comme les ViewModels des écrans, qui n'ont que cet état pour connaître leur document. */
    private class Receiver(val saved: SavedStateHandle) : ViewModel()
}
