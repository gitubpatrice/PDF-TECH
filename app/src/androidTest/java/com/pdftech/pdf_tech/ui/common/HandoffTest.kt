package com.pdftech.pdf_tech.ui.common

import android.app.Activity
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.content.IntentCompat
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.MainActivity
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.files.PDF_TYPE
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.PublishTargets
import com.pdftech.pdf_tech.testing.PublicFiles
import com.pdftech.pdf_tech.testing.allowSharedStorage
import com.pdftech.pdf_tech.testing.newClaims
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Prêter un fichier publié à une autre appli : ce qui peut l'empêcher se dit, et n'arrête pas l'appli. */
class HandoffTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val name = "prêt-${System.nanoTime()}"
    private val source = File(instrumentation.targetContext.cacheDir, "source.pdf")

    @Before
    fun prepare() {
        allowSharedStorage()
        source.writeText("%PDF-1.4")
    }

    @After
    fun clean() {
        source.delete()
        PublicFiles("PDF Tech").clear(startingWith = name)
    }

    /**
     * L'utilisateur l'a supprimé dans une autre appli, puis revient à l'écran du résultat. Android 14 refuse alors d'en prêter
     * le droit, ce qui arrêtait l'appli ; sous les API 26 à 30, il le prête sans rien dire, et c'est le lecteur qui le dira.
     */
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun aFileThatIsGoneIsSaidGone() {
        val draft = PublishTargets(compose.activity, newClaims(compose.activity), suspended = {})
            .open(Destination.AppFolder(), count = 1, CancellationSignal())
            .create("$name.pdf", PDF_TYPE)
        draft.write(source)
        val file = draft.finish()
        assertThat(draft.remove()).isTrue()

        val refusal = compose.runOnUiThread { compose.activity.openElsewhere(file.uri) }

        assertThat(refusal).isEqualTo(uiText(R.string.open_file_gone))
    }

    /** Le choix de l'appli revient à l'utilisateur à chaque fois, et ce n'est pas nous : nous l'ouvrir de nouveau tournerait en rond. */
    @Test
    fun theChoiceIsTheUsers_withoutUs_andToReadOnly() {
        val asked = mutableListOf<Intent>()
        val choosing = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult {
                asked += intent
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        val document = Uri.parse("content://essai/a.pdf")
        instrumentation.addMonitor(choosing)
        try {
            compose.runOnUiThread {
                assertThat(compose.activity.openElsewhere(document)).isNull()
                assertThat(compose.activity.share(document)).isNull()
            }
        } finally {
            instrumentation.removeMonitor(choosing)
        }

        assertThat(asked.map { it.action }).containsExactly(Intent.ACTION_CHOOSER, Intent.ACTION_CHOOSER)
        asked.forEach { chooser ->
            val excluded = IntentCompat.getParcelableArrayExtra(chooser, Intent.EXTRA_EXCLUDE_COMPONENTS, ComponentName::class.java)
            assertThat(excluded).asList().containsExactly(ComponentName(compose.activity, MainActivity::class.java))
        }
        val (view, send) = asked.map {
            checkNotNull(IntentCompat.getParcelableExtra(it, Intent.EXTRA_INTENT, Intent::class.java))
        }
        assertThat(listOf(view.action, view.data, view.type)).containsExactly(Intent.ACTION_VIEW, document, PDF_TYPE).inOrder()
        assertThat(listOf(send.action, IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java), send.type))
            .containsExactly(Intent.ACTION_SEND, document, PDF_TYPE).inOrder()
        listOf(view, send).forEach { assertThat(it.flags and RIGHTS).isEqualTo(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    private companion object {
        const val RIGHTS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
    }
}
