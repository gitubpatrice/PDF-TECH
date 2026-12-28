package com.pdftech.pdf_tech.ui.home

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.data.legacy.LegacyOffer
import org.junit.Rule
import org.junit.Test

/** La carte des documents de la 1.x : proposée une fois, puis seulement rappelée (D-065, E1). */
class LegacyOfferCardTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val asked = mutableListOf<String>()

    @Test
    fun aFirstOfferExplainsItself_andCanWait() {
        show(isPostponed = false)

        compose.onNodeWithText(context.getString(R.string.legacy_explained)).assertExists()
        press(R.string.legacy_later)
        press(R.string.legacy_see)
        assertThat(asked).containsExactly("plus tard", "voir").inOrder()
    }

    @Test
    fun aPostponedOfferOnlyKeepsTheWayIn() {
        show(isPostponed = true)

        compose.onNodeWithText(context.getString(R.string.legacy_explained)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.legacy_later)).assertDoesNotExist()
        press(R.string.legacy_see)
        assertThat(asked).containsExactly("voir")
    }

    private fun show(isPostponed: Boolean) {
        val offer = LegacyOffer(count = 2, sizeBytes = 1, isPostponed)
        compose.setContent { LegacyOfferCard(offer, onSee = { asked += "voir" }, onLater = { asked += "plus tard" }) }
    }

    private fun press(@StringRes text: Int) = compose.onNodeWithText(context.getString(text)).performClick()
}
