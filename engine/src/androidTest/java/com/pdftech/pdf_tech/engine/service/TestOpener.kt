package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import android.system.Os
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpening
import com.pdftech.pdf_tech.engine.write.Workspace
import java.util.concurrent.CopyOnWriteArrayList

/**
 * L'ouvreur des sessions servies dans le processus du test ([SessionCopyTest], [SessionRouteCorpusTest]), et de la sonde dont
 * les calques, des copies aussi, sont refusés ([RefusedOverlayProbeService]) : PdfRenderer,
 * qui note ce qu'il reçoit ([given]). Pour un original ou une copie, [originals] ou [copies] répondent à sa place, s'ils
 * ne sont pas nuls ; [beforeOriginal] passe avant tout original, [beforeCopy] avant toute copie. [spoilsOnRefusal], ce
 * que le choix en sait : vrai, un refus le perd, et le choix demande la copie de précaution, comme sous Android 8 ; faux,
 * non ; nul, comme PdfRenderer. [losesOnRefusal] : un refus le perd en effet ; par défaut, ce que le choix en sait.
 */
internal class TestOpener(
    private val originals: RasterOpening? = null,
    private val copies: RasterOpening? = null,
    private val spoilsOnRefusal: Boolean? = null,
    private val losesOnRefusal: Boolean = spoilsOnRefusal == true,
    private val beforeOriginal: () -> Unit = {},
    private val beforeCopy: () -> Unit = {},
) : RasterOpener {
    val given = CopyOnWriteArrayList<Given>()

    @Volatile
    private var spoiled = false

    override val takesPassword: Boolean get() = PdfRendererOpener.takesPassword
    override val drawsFields: Boolean get() = PdfRendererOpener.drawsFields
    override val refusalSpoils: Boolean get() = spoilsOnRefusal ?: PdfRendererOpener.refusalSpoils
    override val isSpoiled: Boolean get() = spoiled || PdfRendererOpener.isSpoiled

    override fun open(file: ParcelFileDescriptor, password: Password?): RasterOpening {
        val copy = Os.readlink("/proc/self/fd/${file.fd}").contains("/${Workspace.VIEW}/")
        if (copy) beforeCopy() else beforeOriginal()
        val encrypted = namesEncrypt(file)
        val opening = (if (copy) copies else originals) ?: PdfRendererOpener.open(file, password)
        if (losesOnRefusal && opening != RasterOpening.Lost && opening !is RasterOpening.Opened) spoiled = true
        given += Given(copy, encrypted, opened = opening is RasterOpening.Opened)
        return opening
    }

    /** Ce que PdfRenderer a reçu : une copie réécrite ou non, qui porte `/Encrypt` ou non, et s'il l'a ouverte. */
    data class Given(val copy: Boolean, val encrypted: Boolean, val opened: Boolean)
}
