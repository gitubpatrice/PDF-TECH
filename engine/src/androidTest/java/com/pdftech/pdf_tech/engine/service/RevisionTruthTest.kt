package com.pdftech.pdf_tech.engine.service

import android.os.Build
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.document.ArrayBytes
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.DecodingBudget
import com.pdftech.pdf_tech.engine.document.HiddenRevision
import com.pdftech.pdf_tech.engine.document.StructureCheck
import com.pdftech.pdf_tech.engine.pages.HiddenRevisions
import com.pdftech.pdf_tech.engine.pages.RevisionTruth
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.junit.Test
import java.io.File
import java.io.IOException
import com.pdftech.pdf_tech.engine.document.HiddenRevisions as Detection

/**
 * La vérité de la détection des révisions cachées, par l'appareil (D-062, B.5, point 8 ; B.5.4.2) : chaque fichier du
 * corpus, et chaque révision que Pivoter y ajoute (les cas `incremental` de la matrice, joués dans `:pdf`), dessiné par
 * PdfRenderer depuis l'original et depuis sa copie ([RevisionTruth]). Là où il a le défaut (Android 11 à 15), une page
 * qui diffère sous une règle qui ne dit rien de caché est un faux négatif ; ailleurs, aucune page ne diffère. Les faux
 * positifs (« cachée » sans page qui diffère) sont admis, et comptés dans le journal (`RevisionTruth`).
 */
internal class RevisionTruthTest : OracleCaseHarness() {
    private val copies = File(context.noBackupFilesDir, "revision-truth")

    /**
     * S'y ajoute le témoin du défaut, là où il existe : la révision que Pivoter ajoute à `p6/signe-hybride`, que la
     * règle dit cachée et que l'appareil montre. Sans lui, un PdfRenderer corrigé ferait passer ce test à vide.
     */
    @Test
    fun theVersionedCorpusAndItsRevisionsShowWhatTheRuleSays() {
        val judged = judgedOf(CorpusPart.VERSIONED)

        assertWithMessage("une révision cachée que l'appareil montre").that(judged.any(Judged::shown))
            .isEqualTo(HiddenRevisions.onThisDevice)
    }

    @Test
    fun theRealCorpusAndItsRevisionsShowWhatTheRuleSays() {
        judgedOf(CorpusPart.REAL)
    }

    /** Chaque fichier de [part] et chaque révision que Pivoter y ajoute, jugés : aucun faux négatif. */
    private fun judgedOf(part: CorpusPart): List<Judged> {
        part.assumeOnTheDevice()
        PDFBoxResourceLoader.init(context)
        copies.deleteRecursively()
        copies.mkdirs()
        val cases = PivoterOracle.cases(part)
        val inputs = cases.groupBy(OracleCase::input).map { (name, ofTheFile) ->
            judgedInput(name, ofTheFile.first().pdfiumOpensInput)
        }
        val outputs = cases.filter { it.expected.getString("mode") == PivoterOracle.INCREMENTAL }.map(::judgedOutput)
        val all = inputs + outputs
        all.forEach { Log.i(TAG, "$it") }
        Log.i(TAG, "faux positifs : ${all.filter(Judged::falsePositive).map(Judged::name)}")
        copies.deleteRecursively()

        assertWithMessage(all.joinToString("\n", "\n")).that(all.filter(Judged::missed)).isEmpty()
        assertThat(all.count { it.verdict != null }).isGreaterThan(0)
        return all
    }

    /**
     * [name], un fichier du corpus, jugé s'il se peut : PdfRenderer l'ouvre sans mot de passe ([opensWithoutPassword],
     * le fait de l'oracle), ou à partir de l'API 35, avec celui de l'utilisateur, s'il est sain.
     */
    private fun judgedInput(name: String, opensWithoutPassword: Boolean): Judged {
        val facts = Corpus.facts[name] ?: Corpus.realFacts.getValue(name)
        val user = facts.encryption?.user
        return when {
            opensWithoutPassword -> judged(name, Corpus.file(name), "")
            takesPassword && !facts.damaged && !user.isNullOrEmpty() -> judged(name, Corpus.file(name), user)
            else -> Judged(name, unopened(encrypted = facts.encryption != null || facts.encrypted))
        }
    }

    /** La sortie du cas [case], jouée dans `:pdf`, jugée comme une entrée : avec le mot de passe du cas s'il le faut. */
    private fun judgedOutput(case: OracleCase): Judged {
        val name = "${case.id} (sortie)"
        val (fiche, workspace) = played(case)
        val output = outputFileIn(workspace)
        return when {
            fiche.outcome !is Outcome.Done || !output.exists() -> Judged(name, "pas de sortie : ${fiche.outcome}")
            case.pdfiumOpensOutput -> judged(name, output, "")
            takesPassword && case.password != null -> judged(name, output, case.password)
            else -> Judged(name, unopened(encrypted = case.encryptsOutput))
        }.also { directoryOf(workspace).deleteRecursively() }
    }

    /** Pourquoi PdfRenderer n'ouvre pas un fichier, [encrypted] ou non : l'oracle le dit, ou il y faut un mot de passe. */
    private fun unopened(encrypted: Boolean): String = when {
        !encrypted -> "PdfRenderer ne l'ouvre pas"
        !takesPassword -> "chiffré : PdfRenderer n'en prend le mot de passe qu'à partir de l'API 35"
        else -> "chiffré, sans mot de passe utilisateur à donner à PdfRenderer, ou qu'il refuse"
    }

    /** Ce que dit la règle de [file], et les pages que l'appareil dessine autrement depuis l'original et la copie. */
    private fun judged(name: String, file: File, password: String): Judged {
        val source = ArrayBytes(file.readBytes())
        val verdict = Detection.of(source, StructureCheck.chain(source), Long.MAX_VALUE, DecodingBudget(Long.MAX_VALUE)) {}
        val copy = File(copies, "copie.pdf")
        return try {
            Judged(name, verdict, RevisionTruth.differingPages(file, password, copy))
        } catch (refused: IOException) {
            Judged(name, "PdfBox ne le copie pas : $refused")
        } catch (refused: StackOverflowError) {
            // Le moteur le refuse de même, illisible (`Ends`) : sa copie ne se fait pas.
            Judged(name, "PdfBox ne le lit pas : $refused")
        } finally {
            copy.delete()
        }
    }

    /** Un fichier jugé : ce que dit la règle et les pages qui diffèrent ; ou pourquoi il ne se juge pas ([why]). */
    private class Judged(val name: String, val verdict: HiddenRevision?, val differing: Set<Int>, val why: String? = null) {
        constructor(name: String, why: String) : this(name, null, emptySet(), why)

        /**
         * Une page diffère sans que la règle ne la dise cachée là où PdfRenderer a le défaut, ou bien ailleurs. Une
         * inconnue n'en manque aucune : la session dit alors `hidesRevisions`.
         */
        val missed: Boolean
            get() = differing.isNotEmpty() && (verdict == HiddenRevision.NONE || !HiddenRevisions.onThisDevice)

        /** Une révision que la règle dit cachée, et que l'appareil montre : l'original se dessine autrement. */
        val shown: Boolean get() = verdict == HiddenRevision.HIDDEN && differing.isNotEmpty()

        /** La règle dit cachée une révision que l'appareil, qui a le défaut, dessine pourtant pareil : une copie de trop. */
        val falsePositive: Boolean
            get() = HiddenRevisions.onThisDevice && verdict == HiddenRevision.HIDDEN && differing.isEmpty()

        override fun toString() = when (verdict) {
            null -> "$name : non jugé, $why"
            else -> "$name : $verdict, pages qui diffèrent $differing"
        }
    }

    private companion object {
        const val TAG = "RevisionTruth"

        /** PdfRenderer prend un mot de passe, par `LoadParams`. */
        val takesPassword = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
    }
}
