package com.pdftech.pdf_tech.ui.common

import android.app.Instrumentation
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.files.PDF_TYPE
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.PublishTargets
import com.pdftech.pdf_tech.data.outputs.PublishedFile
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

        // Avec un seul lecteur : le choix entre plusieurs est au système, qui prête alors le fichier à notre place.
        val onlyFakeReader = object : ContextWrapper(compose.activity) {
            override fun startActivity(intent: Intent) =
                super.startActivity(intent.setPackage(instrumentation.context.packageName))
        }
        assertThat(compose.runOnUiThread { onlyFakeReader.openElsewhere(file) }).isEqualTo(uiText(R.string.open_file_gone))
    }

    @Test
    fun aPhoneWithoutAViewerSaysSo() {
        val nobody = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (intent.action == Intent.ACTION_VIEW) throw ActivityNotFoundException() else null
        }
        instrumentation.addMonitor(nobody)
        try {
            val file = PublishedFile(Uri.parse("content://essai/a.pdf"), "a.pdf")

            assertThat(compose.runOnUiThread { compose.activity.openElsewhere(file) }).isEqualTo(uiText(R.string.open_no_app))
        } finally {
            instrumentation.removeMonitor(nobody)
        }
    }
}
