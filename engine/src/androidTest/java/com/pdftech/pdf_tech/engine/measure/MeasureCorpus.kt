package com.pdftech.pdf_tech.engine.measure

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.Limits
import com.pdftech.pdf_tech.engine.document.objects
import com.pdftech.pdf_tech.engine.service.OracleCase
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import java.io.File
import java.security.MessageDigest

/**
 * Le corpus de mesure de Pivoter (D-061, E3.2) : son manifeste, l'asset `mesures.json` qu'écrit
 * `tools/make_corpus_mesures.py`, et ses fichiers, que `adb` pousse dans [Corpus.measureFolder]. Chacun est au plafond
 * exact de production, ou un cran au-dessus.
 *
 * Il reste hors de `CorpusPart` : la matrice, les familles et la taille des sorties n'ont pas à tourner des fichiers de
 * 200 Mio.
 */
internal object MeasureCorpus {
    private val manifest: JSONObject by lazy {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        JSONObject(assets.open("mesures.json").use { String(it.readBytes()) })
    }

    /** Ses cas, au format de l'oracle. */
    val cases: List<OracleCase> by lazy { manifest.getJSONArray("cases").objects().map(::OracleCase) }

    /**
     * Ses fichiers sont sur l'appareil, tels que le manifeste les décrit. Absents, le test s'arrête sur une hypothèse :
     * sauté, jamais vert. Présents, chacun doit avoir sa taille et son empreinte, sinon c'est un échec : une copie
     * interrompue, ou un corpus d'une autre génération.
     */
    fun assumeOnTheDevice() {
        val files = manifest.getJSONObject("files")
        val names = files.keys().asSequence().toList()
        assumeTrue("corpus de mesure absent de ${Corpus.measureFolder}", names.any { Corpus.file(it).exists() })
        val wrong = names.filterNot { name ->
            val file = Corpus.file(name)
            val expected = files.getJSONObject(name)
            file.length() == expected.getLong("bytes") && digest(file) == expected.getString("sha256")
        }
        assertWithMessage("corpus de mesure incomplet, ou d'une autre génération : le repousser").that(wrong).isEmpty()
    }

    /**
     * Le corpus est fait pour les plafonds de production de Pivoter : la seule copie de leurs valeurs hors du moteur
     * est ainsi gardée. Sinon, il faut le régénérer.
     */
    fun requireProductionCeilings() {
        val written = manifest.getJSONObject("ceilings").let { ceilings ->
            ceilings.keys().asSequence().associate { LimitKind.valueOf(it) to ceilings.getLong(it) }
        }
        val production = Limits.ROTATE.run { listOf(inputBytes, encryptedInputBytes, objects, pages, revisionBytes) }
            .associate { it.kind to it.ceiling }
        assertWithMessage("corpus de mesure fait pour d'autres plafonds : le régénérer").that(written)
            .isEqualTo(production)
    }

    /** L'empreinte de [file], lue en flux : un fichier de 200 Mio ne tient pas dans le tas du test. */
    private fun digest(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BLOCK_BYTES)
        file.inputStream().use { input ->
            generateSequence { input.read(buffer) }.takeWhile { it >= 0 }.forEach { sha.update(buffer, 0, it) }
        }
        return sha.digest().toHexString()
    }

    private const val BLOCK_BYTES = 1 shl 20
}
