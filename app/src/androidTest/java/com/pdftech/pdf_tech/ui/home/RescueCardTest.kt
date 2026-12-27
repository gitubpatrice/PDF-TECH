package com.pdftech.pdf_tech.ui.home

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.outputs.SuspendedReplacement
import org.junit.Rule
import org.junit.Test

/** La carte d'un document en suspens (D-063, E8) : ce qu'elle propose, et ce qu'elle ne fait pas d'un seul appui. */
class RescueCardTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val asked = mutableListOf<String>()
    private val actions = RescueActions(
        restore = { asked += "remettre" },
        save = { asked += "enregistrer" },
        delete = { asked += "supprimer" },
    )

    /** C'est peut-être le seul exemplaire. */
    @Test
    fun theCopyIsDeletedOnlyOnceConfirmed() {
        show(name = "Contrat.pdf")

        press(R.string.rescue_delete)
        press(R.string.action_cancel)
        assertThat(asked).isEmpty()

        press(R.string.rescue_delete)
        press(R.string.rescue_delete_confirm)
        assertThat(asked).containsExactly("supprimer")
    }

    @Test
    fun theOriginalIsPutBackOnDemand() {
        show(name = "Contrat.pdf")

        press(R.string.rescue_restore)

        assertThat(asked).containsExactly("remettre")
    }

    /** On ne sait plus où remettre la copie : la proposer ne mènerait qu'à un échec. */
    @Test
    fun aDocumentThatIsNoLongerKnownCannotBePutBack() {
        show(name = null)

        compose.onNodeWithText(context.getString(R.string.rescue_text_unknown)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.rescue_restore)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.rescue_save)).assertIsDisplayed()
    }

    @Test
    fun anAnswerInProgressShowsAndLocksTheOthers() {
        show(name = "Contrat.pdf", RescueAnswer(busy = true))

        compose.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertIsDisplayed()
        for (action in listOf(R.string.rescue_restore, R.string.rescue_save, R.string.rescue_delete)) {
            compose.onNodeWithText(context.getString(action)).assertIsNotEnabled()
        }
    }

    @Test
    fun anAnswerThatFailedSaysSo() {
        show(name = "Contrat.pdf", RescueAnswer(busy = false, problem = listOf(uiText(R.string.rescue_not_restored))))

        compose.onNodeWithText(context.getString(R.string.rescue_not_restored)).assertIsDisplayed()
    }

    private fun show(name: String?, answer: RescueAnswer? = null) =
        compose.setContent { RescueCard(SuspendedReplacement("essai", name), answer, actions) }

    private fun press(@StringRes text: Int) = compose.onNodeWithText(context.getString(text)).performClick()
}
