package com.pdftech.pdf_tech.ui.legacy

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.data.legacy.LegacyDocument
import com.pdftech.pdf_tech.testing.allowSharedStorage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Instant

/** L'écran des documents de la 1.x (D-065, E2) : ce qu'il ne fait pas d'un seul appui, et ce qu'il verrouille. */
class LegacyScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val asked = mutableListOf<String>()
    private val actions = LegacyActions(
        moveAll = { asked += "tout" },
        stop = { asked += "arrêter" },
        move = { asked += "déplacer ${it.name}" },
        delete = { asked += "supprimer ${it.name}" },
    )

    @Before
    fun allow() = allowSharedStorage()

    /** C'est peut-être le seul exemplaire. */
    @Test
    fun aDocumentIsDeletedOnlyOnceConfirmed() {
        show(LegacyState(listOf(document("fusion.pdf"))))

        press(R.string.action_delete)
        press(R.string.action_cancel)
        assertThat(asked).isEmpty()

        press(R.string.action_delete)
        confirm(R.string.action_delete)
        assertThat(asked).containsExactly("supprimer fusion.pdf")
    }

    @Test
    fun aDecryptedDocumentIsMovedOnlyOnceConfirmed() {
        show(LegacyState(listOf(document("secret.pdf", isDecrypted = true))))

        press(R.string.legacy_move)
        assertThat(asked).isEmpty()

        confirm(R.string.legacy_move)
        assertThat(asked).containsExactly("déplacer secret.pdf")
    }

    @Test
    fun anOrdinaryDocumentIsMovedAtOnce() {
        show(LegacyState(listOf(document("fusion.pdf"))))

        press(R.string.legacy_move)

        assertThat(asked).containsExactly("déplacer fusion.pdf")
    }

    /** « Tout déplacer » laisserait les déchiffrés : seul devant eux, il ne ferait rien. */
    @Test
    fun moveAllIsOfferedOnlyWhenItWouldMoveSomething() {
        show(LegacyState(listOf(document("secret.pdf", isDecrypted = true))))

        compose.onNodeWithText(context.getString(R.string.legacy_move_all)).assertDoesNotExist()
    }

    @Test
    fun aWorkInProgressLocksTheOthers_andCanBeStopped() {
        show(LegacyState(listOf(document("fusion.pdf")), LegacyProgress(done = 1, total = 2)))

        compose.onNodeWithText(context.getString(R.string.legacy_move_all)).assertDoesNotExist()
        for (action in listOf(R.string.legacy_move, R.string.action_delete)) {
            compose.onNodeWithText(context.getString(action)).assertIsNotEnabled()
        }
        press(R.string.leave_stop)
        assertThat(asked).containsExactly("arrêter")
    }

    @Test
    fun anEmptyListSaysSo_onceItIsKnown() {
        show(LegacyState(emptyList()))

        compose.onNodeWithText(context.getString(R.string.legacy_none)).assertExists()
    }

    private fun show(state: LegacyState) = compose.setContent { LegacyContent(state, actions) }

    private fun document(name: String, isDecrypted: Boolean = false) =
        LegacyDocument(name, sizeBytes = 1, Instant.ofEpochMilli(1), isDecrypted, File("/$name"), listOf(File("/$name")))

    private fun press(@StringRes text: Int) = compose.onNodeWithText(context.getString(text)).performClick()

    /** Le bouton du dialogue : la carte, dessous, en a un du même nom. */
    private fun confirm(@StringRes text: Int) =
        compose.onNode(hasText(context.getString(text)) and hasAnyAncestor(isDialog())).performClick()
}
