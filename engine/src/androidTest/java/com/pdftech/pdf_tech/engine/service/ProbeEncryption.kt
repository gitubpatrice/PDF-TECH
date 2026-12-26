package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.EncryptionProbe
import com.pdftech.pdf_tech.engine.document.PdfMemory
import com.tom_roush.pdfbox.cos.COSName
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel

/**
 * La sonde de chiffrement des sessions de `:probe` (D-062, B.5, point 8) : sur un mot de passe convenu, une sonde qui
 * ne rend pas la main à temps, qui ne conclut rien, ou qui laisse quelque chose derrière elle ; sinon la vraie
 * ([DocumentOpener.probe]).
 * - [LATE] : passé son dernier point d'annulation, elle dort [LATE_MILLIS] ; puis elle rend ce que dit la vraie sonde
 *   sans mot de passe, et dit sa fin par [PROBED] ;
 * - [DEAF] : elle dort une minute sans lire son point d'annulation, comme PdfBox sur un fichier qui le fait boucler ;
 * - [BLIND] : elle ne lit rien, comme d'un chiffré abîmé ou trop gros pour elle : PdfRenderer en juge seul ;
 * - [FAILING] : sa lecture échoue, comme d'un fichier qui ne se lit plus ;
 * - [STARVED] : le tas lui manque, comme à PdfBox sur un fichier qui le remplit ;
 * - [NAMING] : elle lit un nom que rien d'autre n'emploie ([LEFT_NAME]), comme PdfBox ceux d'un document, puis rend ce
 *   que dit la vraie sonde sans mot de passe.
 *
 * Entrée, une sonde qui tarde le dit par [BLOCKED]. L'une et l'autre marque sont des fichiers de sa mémoire de
 * travail, dans l'espace de la session, que le test relit. Elle ne sert qu'à un fichier qui nomme un chiffrement : les
 * autres n'ont pas de sonde.
 */
internal object ProbeEncryption : EncryptionProber {
    val LATE = Password("sonde-tardive")
    val DEAF = Password("sonde-sourde")
    val BLIND = Password("sonde-aveugle")
    val FAILING = Password("sonde-en-echec")
    val STARVED = Password("sonde-affamee")
    val NAMING = Password("sonde-qui-nomme")
    const val BLOCKED = "sonde-bloquee"
    const val PROBED = "sonde-finie"
    const val LATE_MILLIS = 1_500L

    private const val DEAF_MILLIS = 60_000L

    override fun probe(channel: FileChannel, password: Password?, memory: PdfMemory, checkpoint: () -> Unit): EncryptionProbe =
        when (password?.text) {
            LATE.text -> {
                said(memory, BLOCKED)
                checkpoint()
                Thread.sleep(LATE_MILLIS)
                DocumentOpener.probe(channel, null, memory) {}.also { said(memory, PROBED) }
            }
            DEAF.text -> channel.use {
                said(memory, BLOCKED)
                Thread.sleep(DEAF_MILLIS)
                error("sonde sourde plus d'une minute")
            }
            BLIND.text -> channel.use { EncryptionProbe.Unread }
            FAILING.text -> channel.use { throw IOException("sonde en échec") }
            STARVED.text -> channel.use { throw OutOfMemoryError("sonde affamée") }
            NAMING.text -> {
                COSName.getPDFName(LEFT_NAME)
                DocumentOpener.probe(channel, null, memory, checkpoint)
            }
            else -> DocumentOpener.probe(channel, password, memory, checkpoint)
        }

    private fun said(memory: PdfMemory, mark: String) {
        memory.scratchDir.mkdirs()
        File(memory.scratchDir, mark).createNewFile()
    }
}
