package com.pdftech.pdf_tech.ui.navigation

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.browse.Place
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.ui.browse.PLACE_ARGUMENT
import com.pdftech.pdf_tech.ui.common.DOCUMENT_ARGUMENT
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Un document, ou un lieu, traverse la navigation sans s'abîmer (D-067, 5) : une route est du texte, qu'elle code et décode. */
class TextArgumentTest {
    @get:Rule
    val compose = createComposeRule()

    private val names =
        listOf("Relevé été 😀.pdf", "100 % sûr.pdf", "a%20b%2Fc.pdf", "un+deux.pdf", "a?document=b&c#d.pdf", "{document}.pdf")
    private lateinit var controller: NavHostController
    private lateinit var received: SavedStateHandle

    @Before
    fun setUp() {
        compose.setContent {
            controller = rememberNavController()
            NavHost(controller, startDestination = "home") {
                screen(controller, "home") {}
                screen(controller, "document", documentArgument) { Receive() }
                screen(controller, "place", placeArgument) { Receive() }
            }
        }
    }

    @Test
    fun aDocumentArrivesAsItLeft() {
        val refs = names.map { DocumentRef.Local("/storage/emulated/0/Download/$it") } +
            names.map { DocumentRef.Provider("content://essai/tree/primary%3ADocs/document/${Uri.encode("primary:Docs/$it")}") }

        for (ref in refs) {
            compose.runOnIdle { controller.navigate(documentArgument.routeTo("document", ref)) }

            assertThat(compose.runOnIdle { received.get<DocumentRef>(DOCUMENT_ARGUMENT) }).isEqualTo(ref)
        }
    }

    @Test
    fun aPlaceArrivesAsItLeft() {
        val places = listOf(Place.Phone, Place.Volumes) +
            names.map { Place.Disk("/storage/emulated/0/$it") } +
            names.map { Place.Tree("content://essai/tree/primary%3ADocs/document/${Uri.encode("primary:Docs/$it")}") }

        for (place in places) {
            compose.runOnIdle { controller.navigate(placeArgument.routeTo("place", place)) }

            assertThat(compose.runOnIdle { received.get<Place>(PLACE_ARGUMENT) }).isEqualTo(place)
        }
    }

    /** Un outil lancé du catalogue. */
    @Test
    fun aScreenWithoutADocumentReceivesNone() {
        compose.runOnIdle { controller.navigate("document") }

        assertThat(compose.runOnIdle { received.get<DocumentRef>(DOCUMENT_ARGUMENT) }).isNull()
    }

    @Composable
    private fun Receive() {
        received = viewModel { Receiver(createSavedStateHandle()) }.saved
    }

    /** Comme les ViewModels des écrans, qui n'ont que cet état pour connaître leur document. */
    private class Receiver(val saved: SavedStateHandle) : ViewModel()
}
