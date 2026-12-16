package com.pdftech.pdf_tech.engine.service

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.pages.HiddenRevisions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * La matrice corpus × Pivoter (D-061, E1 ; R-09, R-11, R-12, R-17) : chaque cas de `corpus/pivoter.json`, écrit hors
 * du moteur par `tools/make_oracle_pivoter.py`, fait par le vrai service dans `:pdf` et jugé par [OracleCaseHarness],
 * doit finir sur l'issue que l'oracle attend.
 *
 * S'y ajoute la sortie relue par PdfRenderer (le nombre de pages, leurs dimensions tournées). La rotation exacte, le
 * chiffrement et le reste se jugent sur PC (E2, `tools/check_pivoter.py`), sur l'entrée, la sortie et la fiche de
 * chaque cas, exportées dans le stockage externe.
 */
internal class PivoterMatrixTest : OracleCaseHarness() {
    @Test
    fun everyCaseOfTheVersionedCorpusEndsAsAnOutcomeTheOracleAdmits() = everyCaseEndsAsAnOutcomeTheOracleAdmits(
        CorpusPart.VERSIONED,
    )

    @Test
    fun everyCaseOfTheRealCorpusEndsAsAnOutcomeTheOracleAdmits() = everyCaseEndsAsAnOutcomeTheOracleAdmits(
        CorpusPart.REAL,
    )

    private fun everyCaseEndsAsAnOutcomeTheOracleAdmits(part: CorpusPart) {
        part.assumeOnTheDevice()
        val cases = PivoterOracle.cases(part)
        assertCovers(cases, part)
        val export = ProofExport.run(context, part.export(EXPORT))
        val fiches = cases.map { exported(it, File(export, it.id)) }
        ProofExport.write(File(export, FICHES), fiches.map(CaseFiche::json))
        assertEachCaseHeld(fiches)
    }

    /** Le cas joué et jugé, sa sortie relue par PdfRenderer, puis exporté dans [export] avec son entrée et sa sortie. */
    private fun exported(case: OracleCase, export: File): CaseFiche {
        val (fiche, workspace) = played(case)
        val input = Corpus.file(case.input)
        val output = outputFileIn(workspace).takeIf(File::exists)
        if (fiche.outcome is Outcome.Done && output != null) rendered(fiche, input, output)
        export.mkdirs()
        input.copyTo(File(export, EXPORTED_INPUT), overwrite = true)
        output?.copyTo(File(export, EXPORTED_OUTPUT), overwrite = true)
        return fiche
    }

    /**
     * La sortie relue par PdfRenderer : autant de pages que l'oracle en dit, chacune aux dimensions de l'entrée,
     * échangées par un quart ou trois quarts de tour quand elle n'est pas carrée. Seuls s'essaient les fichiers que
     * l'oracle dit lisibles par PdfRenderer (`pdfium`) : il ne reçoit pas de mot de passe avant l'API 35, et sous
     * l'API 26 un document qu'il refuse l'empêche d'en ouvrir aucun autre dans le processus. Un refus est donc un
     * problème, et la fiche dit ce qui ne s'est pas essayé ; la relecture sur PC en juge.
     */
    private fun rendered(fiche: CaseFiche, input: File, output: File) {
        if (!fiche.case.pdfiumOpensOutput) {
            fiche.notes += "sortie chiffrée d'un mot de passe utilisateur : PdfRenderer ne l'ouvre pas"
            return
        }
        when (val after = pagesOf(output)) {
            is Rendering.Refused -> fiche.problems += "PdfRenderer n'ouvre pas la sortie : ${after.reason}"
            is Rendering.Pages -> {
                fiche.renderedPages = after.sizes.size
                if (fiche.case.pages != null && after.sizes.size != fiche.case.pages) {
                    fiche.problems += "${after.sizes.size} pages rendues, ${fiche.case.pages} attendues"
                }
                if (fiche.case.pdfiumOpensInput) {
                    turned(fiche, pagesOf(input), after.sizes, hiddenPages(fiche.case, input))
                } else {
                    fiche.notes += "entrée que PdfRenderer n'ouvre pas : dimensions non comparées"
                }
            }
        }
    }

    /**
     * Chaque page de [after] a les dimensions de celle de [before], tournées comme la demande le dit, sauf celles de
     * [hidden], dont ce PdfRenderer ne voit pas la révision : elles gardent les leurs, et la fiche le dit.
     */
    private fun turned(fiche: CaseFiche, before: Rendering, after: List<Pair<Int, Int>>, hidden: Set<Int>) {
        val quarter = fiche.case.rotation != Rotation.HALF
        when (before) {
            is Rendering.Refused -> fiche.problems += "PdfRenderer n'ouvre pas l'entrée : ${before.reason}"
            is Rendering.Pages -> if (before.sizes.size != after.size) {
                fiche.problems += "${before.sizes.size} pages dans l'entrée, ${after.size} dans la sortie"
            } else {
                before.sizes.zip(after).forEachIndexed { index, (page, rotated) ->
                    val (width, height) = page
                    val expected = when {
                        index in hidden -> page.also {
                            fiche.notes += "page ${index + 1} : révision que PdfRenderer ne voit pas (D-061, E4)"
                        }
                        quarter && width != height -> height to width
                        else -> page
                    }
                    if (rotated != expected) fiche.problems += "page ${index + 1} : $rotated, attendu $expected"
                }
            }
        }
    }

    /**
     * Les pages de [input] dont ce PdfRenderer ne voit pas la révision ([HiddenRevisions], D-061, E4) : aucune hors
     * d'Android 11 à 15, ni quand le cas n'ajoute pas de révision.
     */
    private fun hiddenPages(case: OracleCase, input: File): Set<Int> {
        if (!HiddenRevisions.onThisDevice || case.expected.getString("mode") != PivoterOracle.INCREMENTAL) return emptySet()
        PDFBoxResourceLoader.init(context)
        return HiddenRevisions.pagesOf(input, case.password.orEmpty())
    }

    /** Largeur et hauteur de chaque page de [file], en points, ou ce que dit PdfRenderer en le refusant. */
    private fun pagesOf(file: File): Rendering {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return try {
            PdfRenderer(descriptor).use { pages ->
                Rendering.Pages(
                    (0 until pages.pageCount).map { index -> pages.openPage(index).use { it.width to it.height } },
                )
            }
        } catch (refused: IOException) {
            descriptor.close()
            Rendering.Refused("$refused")
        } catch (refused: SecurityException) {
            descriptor.close()
            Rendering.Refused("$refused")
        }
    }

    /** Ce que PdfRenderer lit d'un fichier : ses pages, ou son refus. */
    private sealed interface Rendering {
        class Pages(val sizes: List<Pair<Int, Int>>) : Rendering

        class Refused(val reason: String) : Rendering
    }

    /**
     * L'oracle joue chaque fichier de [part] ; sur le corpus versionné, il couvre en plus chaque genre d'issue, et des
     * sorties que PdfRenderer relit avec leur entrée : régénéré plus pauvre, il ferait passer ce test à vide. Le corpus
     * réel n'a pas à tout couvrir : ses fichiers sont choisis pour leurs producteurs, pas pour leurs issues.
     */
    private fun assertCovers(cases: List<OracleCase>, part: CorpusPart) {
        val files = if (part == CorpusPart.REAL) Corpus.realFacts else Corpus.facts
        assertThat(cases.map { it.input }.toSet()).containsExactlyElementsIn(files.keys)
        if (part == CorpusPart.REAL) return
        assertThat(cases.map { it.expected.getString("mode") }.toSet())
            .containsExactly(PivoterOracle.REFUSED, PivoterOracle.FULL, PivoterOracle.INCREMENTAL)
        assertThat(cases.filter { it.pdfiumOpensInput && it.pdfiumOpensOutput }.map { it.rotation }.toSet())
            .containsExactlyElementsIn(Rotation.entries)
        assertThat(cases.map { it.rotation }.toSet()).containsExactlyElementsIn(Rotation.entries)
    }

    private companion object {
        const val EXPORT = "matrice"
        const val FICHES = "fiches.json"
        const val EXPORTED_INPUT = "entree.pdf"
        const val EXPORTED_OUTPUT = "sortie.pdf"
    }
}
