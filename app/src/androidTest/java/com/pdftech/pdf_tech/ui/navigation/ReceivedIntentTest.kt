package com.pdftech.pdf_tech.ui.navigation

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.MainActivity
import com.pdftech.pdf_tech.R
import org.junit.After
import org.junit.Rule
import org.junit.Test

/**
 * L'activité est exportée : un `Intent` ne choisit pas l'écran qu'elle ouvre (D-066, A3).
 *
 * Il part d'ici, donc de notre paquet : la navigation n'obéit qu'à celui-là, et refuserait d'elle-même celui d'une autre
 * appli.
 */
class ReceivedIntentTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val intent = Intent(instrumentation.targetContext, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    private var opened: Activity? = null

    @After
    fun close() {
        opened?.finish()
    }

    /** Les identifiants sont ceux que la navigation calcule : 0 pour un graphe sans route, une empreinte pour un écran. */
    @Test
    fun anIntentThatNamesAScreenOpensTheHomeAllTheSame() {
        intent.putExtra(SCREEN_IDS, intArrayOf(0, "android-app://androidx.navigation/legacy".hashCode()))

        val activity = open()

        compose.onNodeWithText(activity.getString(R.string.tool_rotate_summary)).assertIsDisplayed()
    }

    @Test
    fun nothingOfTheIntentIsLeft() {
        val address = Uri.parse("content://essai/document/entree.pdf")
        intent.putExtra("essai", true).data = address
        intent.clipData = ClipData.newRawUri(null, address)

        val left = open().intent

        assertThat(listOf(left.data, left.clipData, left.extras)).containsExactly(null, null, null)
    }

    private fun open(): Activity = instrumentation.startActivitySync(intent).also { opened = it }

    private companion object {
        const val SCREEN_IDS = "android-support-nav:controller:deepLinkIds"
    }
}
