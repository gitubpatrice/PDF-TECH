package com.pdftech.pdf_tech.engine.raster

import android.graphics.Color
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.document.ContentPdf
import org.junit.After
import org.junit.Test
import java.io.File

/**
 * Ce que PdfRenderer dessine de lui-même par-dessus une page (D-028 ; D-062, D.4.0) : la prémisse du calque des
 * annotations, mesurée sur chaque version d'Android. Il ne dessine aucun balisage ; à partir d'Android 15, il dessine les
 * champs de formulaire pour une appli qui vise l'API 35. Une version qui en ferait plus fait échouer ce test, avant que
 * l'utilisateur voie ses annotations en double.
 */
class PlatformDrawingTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = File(context.noBackupFilesDir, "annotations-de-la-plateforme.pdf")

    @After
    fun tearDown() {
        file.delete()
    }

    @Test
    fun pdfRendererDrawsFormFieldsFromAndroid15AndNothingElse() {
        // La règle suit ce que vise l'APK : sous 35, ce test ne dirait rien de l'appli, qui vise la 36.
        assertThat(context.applicationInfo.targetSdkVersion).isAtLeast(Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val drawsFields = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM

        assertThat(drawn()).containsExactlyEntriesIn(
            mapOf(CONTENT to true, HIGHLIGHT to false, FIELD to drawsFields, ORPHAN_FIELD to drawsFields),
        )
    }

    /** Pour chacun des quatre carrés de la page, s'il est noir une fois la page rendue. */
    private fun drawn(): Map<String, Boolean> {
        write()
        val opening = PdfRendererOpener.open(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), password = null)
        return (opening as RasterOpening.Opened).document.use { document ->
            val image = checkNotNull(document.render(0, PageFrame(PAGE_WIDTH, maxPixels = Long.MAX_VALUE))).image
            SQUARES.withIndex().associate { (index, name) ->
                name to (Color.red(image.getPixel(index * STEP + SIDE / 2, SIDE / 2)) < DARK)
            }.also { image.recycle() }
        }
    }

    /**
     * Quatre carrés noirs le long du bord haut : l'un dans le contenu, les autres par l'apparence d'une annotation. Le champ
     * orphelin est dans les `/Annots` de la page, mais pas dans les `/Fields` du formulaire.
     */
    private fun write() {
        ContentPdf.document("0 g 0 ${PAGE_HEIGHT - SIDE} $SIDE $SIDE re f", more = "/Annots [50 0 R 51 0 R 52 0 R]")
            .put(1, "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [51 0 R] >> >>")
            .put(50, annotation(1, "/Subtype /Highlight"))
            .put(51, annotation(2, "/Subtype /Widget /FT /Tx /T (un)"))
            .put(52, annotation(3, "/Subtype /Widget /FT /Tx /T (deux)"))
            .put(60, ContentPdf.stream("0 g 0 0 $SIDE $SIDE re f", more = "/Type /XObject /Subtype /Form /BBox [0 0 $SIDE $SIDE]"))
            .write(file)
    }

    private fun annotation(square: Int, more: String): String {
        val left = square * STEP
        return "<< /Type /Annot /F 4 /P 10 0 R /Rect [$left ${PAGE_HEIGHT - SIDE} ${left + SIDE} $PAGE_HEIGHT] /AP << /N 60 0 R >> $more >>"
    }

    private companion object {
        const val PAGE_WIDTH = 612
        const val PAGE_HEIGHT = 792
        const val SIDE = 50
        const val STEP = 100
        const val DARK = 128

        const val CONTENT = "contenu"
        const val HIGHLIGHT = "surlignage"
        const val FIELD = "champ"
        const val ORPHAN_FIELD = "champ hors du formulaire"
        val SQUARES = listOf(CONTENT, HIGHLIGHT, FIELD, ORPHAN_FIELD)
    }
}
