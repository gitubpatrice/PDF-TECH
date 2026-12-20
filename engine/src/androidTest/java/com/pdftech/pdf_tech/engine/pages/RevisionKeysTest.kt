package com.pdftech.pdf_tech.engine.pages

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.document.ArrayBytes
import com.pdftech.pdf_tech.engine.document.DecodingBudget
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.HiddenRevision
import com.pdftech.pdf_tech.engine.document.ImageKeys
import com.pdftech.pdf_tech.engine.document.StructureCheck
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import com.pdftech.pdf_tech.engine.document.HiddenRevisions as Detection

/**
 * La règle de la détection ([Detection]) éprouvée clé par clé par l'appareil (D-062, B.5, point 8 ; B.5.4.2) : ses clés
 * neutres ne changent pas ce que PdfRenderer dessine, et une clé de l'image le change là où il cache la révision.
 *
 * Chaque cas part du même hybride à la manière de Word ([KeysDocument], la forme qu'E4 a mesurée), dont la page, le
 * nœud, le catalogue, les ressources et l'état graphique sont membres d'un flux d'objets ; un ajout en table classique
 * ([HandWrittenPdf.updated]) redéfinit l'un d'eux, une clé changée. Le juge ([RevisionTruth]) dessine chaque page depuis
 * l'original et depuis sa copie par PdfBox : sur un appareil qui a le défaut, l'original montre l'objet d'avant.
 */
class RevisionKeysTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.noBackupFilesDir, "revision-keys")

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        folder.deleteRecursively()
        folder.mkdirs()
    }

    @After
    fun tearDown() {
        folder.deleteRecursively()
    }

    /** Chaque clé neutre de la règle a son cas, et rien d'autre n'en a : une clé ajoutée à la règle s'éprouve ici. */
    @Test
    fun everyNeutralKeyOfTheRuleHasItsCase() {
        assertThat(KeysDocument.PAGE_NEUTRAL.keys).containsExactlyElementsIn(ImageKeys.PAGE_NEUTRAL)
        assertThat(KeysDocument.CATALOG_NEUTRAL.keys).containsExactlyElementsIn(ImageKeys.CATALOG_NEUTRAL)
    }

    /**
     * Une clé neutre changée seule, sur la page, sur le nœud ou sur le catalogue : la règle ne dit rien de caché, et
     * PdfRenderer dessine la même image depuis l'original et depuis la copie, même là où il montre l'objet d'avant. Sa
     * valeur changerait l'image s'il la suivait : une annotation qui couvre la page, des cadres plus petits qu'elle…
     */
    @Test
    fun aNeutralKeyChangedAloneChangesNothingPdfRendererDraws() {
        val judged = KeysDocument.neutralCases().map(::judged)

        assertWithMessage(judged.joinToString("\n", "\n"))
            .that(judged.filter { it.verdict != HiddenRevision.NONE || it.differing.isNotEmpty() })
            .isEmpty()
    }

    /**
     * Une clé de l'image, ou un objet d'un autre type : la règle dit la révision cachée. Là où PdfRenderer a le défaut,
     * l'original se dessine autrement que la copie quand la valeur change le dessin ([KeyCase.drawn]) ; ailleurs,
     * jamais.
     */
    @Test
    fun aKeyOfTheImageHidesTheRevisionWherePdfRendererShowsTheOldObject() {
        val judged = KeysDocument.imageCases().map(::judged)

        assertWithMessage(judged.joinToString("\n", "\n"))
            .that(judged.filterNot { it.verdict == HiddenRevision.HIDDEN && it.showsAsExpected })
            .isEmpty()
    }

    private fun judged(case: KeyCase): Judged {
        val base = KeysDocument.write(File(folder, "base.pdf"))
        val file = HandWrittenPdf.updated(base, mapOf(case.redefined()), File(folder, "${case.name}.pdf"))
        val source = ArrayBytes(file.readBytes())
        val verdict = Detection.of(source, StructureCheck.chain(source), Long.MAX_VALUE, DecodingBudget(Long.MAX_VALUE)) {}
        val differing = RevisionTruth.differingPages(file, "", File(folder, "${case.name}-copie.pdf"))
        return Judged(case.name, verdict, differing, expectsDifference = case.drawn && HiddenRevisions.onThisDevice)
    }

    /**
     * Ce qu'un cas a donné : ce que dit la règle, et les pages que l'appareil dessine autrement depuis l'original ; il
     * en attend si [expectsDifference].
     */
    private class Judged(val name: String, val verdict: HiddenRevision, val differing: Set<Int>, val expectsDifference: Boolean) {
        val showsAsExpected: Boolean get() = differing.isNotEmpty() == expectsDifference

        override fun toString() = "$name : $verdict, pages qui diffèrent $differing (${if (expectsDifference) "attendu" else "aucune"})"
    }
}
