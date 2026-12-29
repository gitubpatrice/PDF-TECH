package com.pdftech.pdf_tech.ui.tools.rotate

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.MainActivity
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.FickleProvider.Mood
import com.pdftech.pdf_tech.testing.PublicFiles
import com.pdftech.pdf_tech.testing.allowSharedStorage
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Pivoter comme l'utilisateur le voit, de l'accueil au fichier dans `Documents/PDF Tech/` (D-063, G.4) : le vrai graphe,
 * le vrai `:pdf`, la vraie porte. Seul le sélecteur du système est remplacé : il rend tout de suite [picked].
 */
class RotateEndToEndTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val documents = FickleDocuments(instrumentation.targetContext.contentResolver)
    private val published = PublicFiles("PDF Tech")
    private val name = "essai-${System.nanoTime()}"
    private lateinit var picked: Uri

    private val picker = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
            when (intent.action) {
                Intent.ACTION_OPEN_DOCUMENT -> Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(picked))
                Intent.ACTION_CREATE_DOCUMENT ->
                    Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(documents.document(ELSEWHERE)))
                else -> null
            }
    }

    @Before
    fun prepare() {
        allowSharedStorage()
        documents.clear()
        picked = documents.document("$name.pdf", onePagePdf(rotation = 90))
        instrumentation.addMonitor(picker)
    }

    @After
    fun clean() {
        instrumentation.removeMonitor(picker)
        documents.clear()
        published.clear(startingWith = name)
    }

    /** La page, déjà tournée de 90°, l'est de 90° de plus : elle ne revient pas à 90 (défaut 13 de la 1.13.7). */
    @Test
    fun aDocumentIsRotatedAndSavedInTheAppFolder() {
        openRotate()

        rotate()
        waitFor(R.string.saved_title)

        compose.onNodeWithText(output).assertIsDisplayed()
        assertThat(published.read(output).decodeToString()).contains("/Rotate 180")
    }

    /** « Ouvrir » reste chez nous : l'écran du document propose la suite, et le pivote de nouveau sans le chercher. */
    @Test
    fun theOutputOpensOnItsOwnScreen_andGoesBackIntoATool() {
        openRotate()
        rotate()
        waitFor(R.string.saved_title)

        button(R.string.action_open).performScrollTo().performClick()
        waitFor(R.string.document_tools)
        waitFor(output)
        button(R.string.tool_rotate_title).performScrollTo().performClick()
        waitFor(R.string.tool_rotate_action)
        rotate()
        waitFor(R.string.saved_title)

        val again = "$name – ${text(R.string.rotate_output_suffix)} – ${text(R.string.rotate_output_suffix)}.pdf"
        assertThat(published.read(again).decodeToString()).contains("/Rotate 270")
    }

    /** Déjà enregistrée dans le dossier de l'appli, la sortie s'enregistre encore là où l'utilisateur le veut. */
    @Test
    fun aRotatedDocumentIsAlsoSavedWhereTheUserWants() {
        openRotate()
        rotate()
        waitFor(R.string.saved_title)

        button(R.string.action_save_as).performScrollTo().performClick()

        waitFor(ELSEWHERE)
        assertThat(documents.read(ELSEWHERE)).isEqualTo(published.read(output))
    }

    /** Un fournisseur muet ne tient pas l'écran : quitter le demande, puis rend l'accueil. */
    @Test
    fun leavingDuringTheWorkAsksFirst() {
        documents.mood(Mood.NeverAnswers)
        openRotate()
        rotate()
        waitFor(R.string.state_checking)

        compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        button(R.string.leave_stay).performClick()
        button(R.string.state_checking).assertIsDisplayed()

        compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        button(R.string.leave_stop).performClick()

        waitFor(R.string.tool_rotate_summary)
    }

    /** Annulé, l'outil revient aux réglages, le document toujours choisi. */
    @Test
    fun cancellingComesBackToTheSettings() {
        documents.mood(Mood.NeverAnswers)
        openRotate()
        rotate()
        waitFor(R.string.state_checking)

        button(R.string.action_cancel).performClick()

        waitFor(R.string.tool_rotate_action)
        compose.onNodeWithText("$name.pdf").assertIsDisplayed()
    }

    /**
     * Un AES-128 qui interdit à l'utilisateur d'assembler : son mot de passe l'ouvre sans suffire, celui du propriétaire
     * suffit. Il sert encore au même document, et s'oublie quand on en choisit un autre.
     */
    @Test
    fun aPasswordIsAskedUntilTheOwnersIsGivenThenForgottenWithTheDocument() {
        pickFromCorpus("chiffre-aes-128.pdf")
        openRotate()
        rotate()
        waitFor(R.string.refusal_password_required)
        button(R.string.tool_rotate_action).assertIsNotEnabled()
        assertThat(isSecure()).isTrue()

        type(R.string.password_label, USER)
        val shown = button(R.string.password_label).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertThat(shown).isEqualTo("•".repeat(USER.length))
        rotate()
        waitFor(R.string.password_owner_label)
        type(R.string.password_owner_label, OWNER)
        rotate()
        waitFor(R.string.saved_title)
        assertThat(isSecure()).isFalse()
        assertThat(published.read(output).toString(Charsets.ISO_8859_1)).contains("/Encrypt")

        button(R.string.action_back_to_settings).performScrollTo().performClick()
        rotate()
        waitFor(R.string.saved_title)

        button(R.string.action_back_to_settings).performScrollTo().performClick()
        button(R.string.document_change).performClick()
        rotate()
        waitFor(R.string.refusal_password_required)
    }

    /** Un AES-256 à réparer : les deux mots de passe se demandent ensemble, et ensemble de nouveau s'ils sont faux. */
    @Test
    fun aDamagedEncryptedDocumentTakesBothPasswords() {
        pickFromCorpus("p6/chiffre-aes256-xref-faux.pdf")
        openRotate()
        rotate()
        waitFor(R.string.refusal_password_required)
        type(R.string.password_label, USER)
        rotate()
        waitFor(R.string.password_user_label)

        type(R.string.password_owner_label, "faux")
        type(R.string.password_user_label, USER)
        rotate()
        waitFor(R.string.refusal_wrong_password)

        type(R.string.password_owner_label, OWNER)
        type(R.string.password_user_label, USER)
        rotate()
        waitFor(R.string.saved_title)
    }

    private fun pickFromCorpus(path: String) {
        picked = documents.document("$name.pdf", instrumentation.context.assets.open(path).use { it.readBytes() })
    }

    private fun rotate() {
        button(R.string.tool_rotate_action).performScrollTo().performClick()
    }

    private fun type(@StringRes field: Int, password: String) = button(field).performScrollTo().performTextInput(password)

    private fun isSecure(): Boolean =
        compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    private val output: String get() = "$name – ${text(R.string.rotate_output_suffix)}.pdf"

    private fun openRotate() {
        button(R.string.home_tab_tools).performClick()
        button(R.string.tool_rotate_title).performClick()
        button(R.string.document_pick).performClick()
        waitFor(R.string.tool_rotate_action)
    }

    private fun waitFor(@StringRes id: Int) = waitFor(text(id))

    private fun waitFor(text: String) = try {
        compose.waitUntil(WORK_MILLIS) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    } catch (late: ComposeTimeoutException) {
        val shown = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
            .flatMap { it.config[SemanticsProperties.Text] }
        throw AssertionError("« $text » attendu ; l'écran montre $shown", late)
    }

    private fun button(@StringRes id: Int): SemanticsNodeInteraction = compose.onNodeWithText(text(id))

    /** Dans la langue de l'activité, celle que l'écran montre. */
    private fun text(@StringRes id: Int): String = compose.activity.getString(id)

    private companion object {
        const val WORK_MILLIS = 20_000L

        /** Le document que rend le sélecteur de « Enregistrer sous… ». */
        const val ELSEWHERE = "ailleurs.pdf"

        /** Les mots de passe de tout le corpus (`tools/corpus_passwords.py`). */
        const val USER = "motdepasse"
        const val OWNER = "proprietaire"

        /** Un PDF d'une page vide, tournée de [rotation] degrés, sa table des objets juste. */
        fun onePagePdf(rotation: Int): ByteArray {
            val objects = listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 300] /Rotate $rotation >>",
            )
            val file = StringBuilder("%PDF-1.4\n")
            val offsets = objects.mapIndexed { index, content ->
                file.length.also { file.append("${index + 1} 0 obj\n$content\nendobj\n") }
            }
            val table = file.length
            file.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
            offsets.forEach { file.append("%010d 00000 n \n".format(it)) }
            file.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$table\n%%EOF\n")
            return file.toString().toByteArray()
        }
    }
}
