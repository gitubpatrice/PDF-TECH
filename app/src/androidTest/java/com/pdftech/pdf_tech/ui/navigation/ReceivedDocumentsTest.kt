package com.pdftech.pdf_tech.ui.navigation

import android.app.Activity
import android.app.Instrumentation.ActivityMonitor
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Parcel
import android.os.Parcelable
import androidx.annotation.StringRes
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.MainActivity
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.data.files.PDF_TYPE
import com.pdftech.pdf_tech.testing.FickleDocuments
import kotlinx.parcelize.Parcelize
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Un document reçu d'une autre appli, dans la vraie activité (D-066, B ; D-068). Sans `ActivityScenario`, qui reconnaît
 * l'activité à son `Intent` : elle vide le sien.
 */
class ReceivedDocumentsTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fickle = FickleDocuments(context.contentResolver)
    private val main = ComponentName(context, MainActivity::class.java)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var opened: Activity? = null
    private lateinit var document: Uri

    @Before
    fun prepare() {
        fickle.clear()
        document = fickle.document(NAME, "%PDF-1.4".encodeToByteArray())
    }

    @After
    fun clean() {
        close()
        fickle.clear()
    }

    /** Ouvert, sans entrer dans les récents : sa permission, qu'on pourrait garder, n'est pas prise (D-066, B6). */
    @Test
    fun aDocumentToOpenTakesThePlaceOfTheHome() {
        val activity = launch(opening(document))

        waitFor(NAME)
        assertThat(context.contentResolver.persistedUriPermissions.map { it.uri }).doesNotContain(document)
        back()

        waitUntilClosed(activity)
    }

    @Test
    fun aDocumentSentOpensToo() {
        launch(Intent(Intent.ACTION_SEND).setComponent(main).setType(PDF_TYPE).putExtra(Intent.EXTRA_STREAM, document))

        waitFor(NAME)
    }

    /** Il s'ouvre par-dessus l'outil, dans la même activité ; le retour y ramène (D-066, B4). */
    @Test
    fun aDocumentReceivedDuringAToolComesOnTopOfIt() {
        val activity = launch(Intent(Intent.ACTION_MAIN).setComponent(main)) as MainActivity
        compose.onNodeWithText(text(R.string.home_tab_tools)).performClick()
        waitFor(text(R.string.tool_rotate_title))
        node(R.string.tool_rotate_title).performScrollTo().performClick()
        waitFor(text(R.string.document_pick))

        instrumentation.runOnMainSync { activity.startActivity(opening(document)) }
        waitFor(NAME)
        // Une seconde activité ramènerait aussi à l'outil, mais l'appli y serait deux fois : la première resterait en pause.
        compose.waitUntil(SHOWN_MILLIS) { activity.lifecycle.currentState == Lifecycle.State.RESUMED }
        back()

        waitFor(text(R.string.document_pick))
    }

    /** Une mort de l'appli rend à l'activité l'`Intent` entier, qu'elle avait vidé : il ne s'ouvre pas une seconde fois. */
    @Test
    fun aDocumentOpensOnce_evenAfterTheAppHasDied() {
        val activity = launch(opening(document))
        waitFor(NAME)

        val recreated = recreate(activity) { it.setDataAndType(document, PDF_TYPE) }
        waitFor(NAME)
        back()

        waitUntilClosed(recreated)
    }

    @Test
    fun aDocumentDoesNotComeBackFromTheListOfRecentApps() {
        launch(opening(document).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))

        waitFor(text(R.string.home_open))
    }

    /** Rien à une autre appli : ni un fichier, ni notre propre fournisseur, qui prêterait ensuite avec notre droit, ni rien. */
    @Test
    fun whatIsNotADocumentOfAnotherAppOpensTheHome() {
        val ours = Uri.parse("content://${context.packageName}.fileprovider/sorties/a.pdf")
        listOf(ours, Uri.parse("file:///sdcard/Download/a.pdf"), null).forEach { address ->
            launch(opening(address))

            waitFor(text(R.string.home_open))
            close()
        }
    }

    /** Un expéditeur peut joindre un objet d'une classe que nous n'avons pas : jusqu'à Android 12, aucun extra ne se lit plus. */
    @Test
    fun aStreamBesideAnUnknownObjectIsStillFound() {
        val sent = Intent(Intent.ACTION_SEND).setType(PDF_TYPE)
            .putExtra(Intent.EXTRA_STREAM, document)
            .putExtra("inconnu", Unknown(1))
        // Ce que fait Android au départ de l'expéditeur.
        sent.clipData = ClipData.newRawUri(null, document)

        val received = Parcel.obtain().run {
            sent.writeToParcel(this, 0)
            setDataPosition(0)
            Intent.CREATOR.createFromParcel(this).also { recycle() }
        }
        received.setExtrasClassLoader(Intent::class.java.classLoader)

        assertThat(received.receivedDocument()).isEqualTo(document)
    }

    /** Ce que l'appli installée annonce aux autres. */
    @Test
    fun theOtherAppsAreOfferedOnlyWhatWeOpen() {
        val content = Uri.parse("content://ailleurs/a.pdf")

        assertThat(isOffered(Intent(Intent.ACTION_VIEW).setDataAndType(content, PDF_TYPE))).isTrue()
        assertThat(isOffered(Intent(Intent.ACTION_SEND).setType(PDF_TYPE))).isTrue()
        assertThat(isOffered(Intent(Intent.ACTION_VIEW).setDataAndType(content, "image/png"))).isFalse()
        assertThat(isOffered(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("file:///a.pdf"), PDF_TYPE))).isFalse()
    }

    private fun isOffered(intent: Intent): Boolean =
        context.packageManager.queryIntentActivities(intent.setPackage(context.packageName), 0).isNotEmpty()

    private fun opening(address: Uri?) = Intent(Intent.ACTION_VIEW).setComponent(main).setDataAndType(address, PDF_TYPE)

    private fun launch(intent: Intent): Activity {
        val alone = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        return instrumentation.startActivitySync(intent.addFlags(alone)).also { opened = it }
    }

    /** Recrée [activity], à qui Android rend son `Intent` d'origine : [restore] le remet. */
    private fun recreate(activity: Activity, restore: (Intent) -> Unit): Activity {
        val next = ActivityMonitor(MainActivity::class.java.name, null, false)
        instrumentation.addMonitor(next)
        instrumentation.runOnMainSync {
            restore(activity.intent)
            activity.recreate()
        }
        return checkNotNull(next.waitForActivityWithTimeout(SHOWN_MILLIS)).also {
            instrumentation.removeMonitor(next)
            opened = it
        }
    }

    private fun close() {
        opened?.let { activity ->
            activity.finish()
            waitUntilClosed(activity)
        }
        opened = null
    }

    private fun back() = compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()

    private fun waitUntilClosed(activity: Activity) = compose.waitUntil(CLOSED_MILLIS) { activity.isDestroyed }

    private fun waitFor(shown: String) {
        compose.waitUntil(SHOWN_MILLIS) { compose.onAllNodesWithText(shown).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(shown).assertIsDisplayed()
    }

    private fun node(@StringRes id: Int): SemanticsNodeInteraction = compose.onNodeWithText(text(id))

    private fun text(@StringRes id: Int): String = context.getString(id)

    @Parcelize
    private data class Unknown(val value: Int) : Parcelable

    private companion object {
        const val NAME = "reçu.pdf"
        const val SHOWN_MILLIS = 15_000L
        const val CLOSED_MILLIS = 10_000L
    }
}
