package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.Opening
import com.pdftech.pdf_tech.engine.document.PdfMemory
import com.pdftech.pdf_tech.engine.document.disguisedOutOfMemory
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.pdmodel.DefaultResourceCache
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import java.io.File
import java.nio.channels.FileChannel
import java.util.concurrent.TimeUnit

/**
 * L'ouverture de PdfBox des analyses de `:probe` (D-062, B.4, point 6) : sur un mot de passe convenu, une analyse qui ne
 * finit pas d'elle-même, comme PdfBox sur un document qui le fait boucler ; sinon l'ouverture unique.
 * - [LOOPS] : elle lit son point d'annulation toutes les [STEP_MILLIS], une minute au plus ;
 * - [DEAF] : elle dort une minute sans le lire, comme une boucle sans point d'annulation ;
 * - [EXHAUSTS] : elle lève un manque de mémoire, comme PdfBox sur un document qui épuise le tas ;
 * - [EXHAUSTS_DISGUISED] : de même, sous la forme qu'Android lui donne parfois (`meansOutOfMemory`) ;
 * - [EXHAUSTS_LATER] : elle réussit, et c'est la première police qu'une tâche lit qui épuise le tas (D.2.3).
 *
 * Entrée dans sa boucle, elle le dit par [BLOCKED], un fichier de sa mémoire de travail, dans l'espace de la session :
 * le test sait alors l'analyse en cours. PdfRenderer ignore le mot de passe d'une session ; seule l'analyse le lit.
 */
internal object ProbeAnalysis : PdfBoxOpener {
    val LOOPS = Password("analyse-qui-boucle")
    val DEAF = Password("analyse-sourde")
    val EXHAUSTS = Password("analyse-qui-epuise")
    val EXHAUSTS_DISGUISED = Password("analyse-qui-epuise-deguisee")
    val EXHAUSTS_LATER = Password("tache-qui-epuise")
    const val BLOCKED = "analyse-bloquee"

    private const val BLOCKED_MILLIS = 60_000L
    private const val STEP_MILLIS = 10L

    override fun open(channel: FileChannel, password: Password?, memory: PdfMemory, checkpoint: () -> Unit): Opening =
        when (password?.text) {
            LOOPS.text -> channel.use { blocked(memory, checkpoint) }
            DEAF.text -> channel.use { blocked(memory) {} }
            EXHAUSTS.text -> channel.use { throw OutOfMemoryError("la sonde épuise le tas dans l'analyse") }
            EXHAUSTS_DISGUISED.text -> channel.use { throw disguisedOutOfMemory() }
            EXHAUSTS_LATER.text -> DocumentOpener.open(channel, null, memory, checkpoint).also { opening ->
                (opening as Opening.Opened).document.document.resourceCache = ExhaustingCache
            }
            else -> DocumentOpener.open(channel, password, memory, checkpoint)
        }

    private object ExhaustingCache : DefaultResourceCache() {
        override fun getFont(indirect: COSObject): PDFont = throw OutOfMemoryError("la sonde épuise le tas dans une tâche")
    }

    /** Dit l'analyse bloquée, puis fait [step] toutes les [STEP_MILLIS], une minute au plus ; n'ouvre jamais rien. */
    private fun blocked(memory: PdfMemory, step: () -> Unit): Nothing {
        memory.scratchDir.mkdirs()
        File(memory.scratchDir, BLOCKED).createNewFile()
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(BLOCKED_MILLIS)
        while (System.nanoTime() < until) {
            step()
            Thread.sleep(STEP_MILLIS)
        }
        error("analyse bloquée plus d'une minute")
    }
}
