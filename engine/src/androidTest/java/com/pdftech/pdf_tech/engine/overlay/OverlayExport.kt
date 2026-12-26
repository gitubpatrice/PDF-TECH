package com.pdftech.pdf_tech.engine.overlay

import android.content.Context
import com.pdftech.pdf_tech.engine.service.ProofExport
import com.pdftech.pdf_tech.engine.write.FullWriter
import org.json.JSONObject
import java.io.File

/**
 * Les calques d'une exécution de [suite], exportés pour le juge du PC (`tools/check_calque.py` ; D-062, « Le juge du calque ») :
 * par page jugée, une fiche de `fiches.json`, et le calque construit à côté. PDFium y dessine la page puis son calque, et
 * compare à ce qu'il fait seul de la page et de ses annotations.
 */
internal class OverlayExport(context: Context, suite: String) {
    private val run = ProofExport.run(context, suite).apply { mkdirs() }
    private val fiches = mutableListOf<JSONObject>()

    /** Le calque [overlay] de la page [page] (la première : 0) de [source], un fichier du corpus. */
    fun corpusPage(source: String, page: Int, overlay: Overlay) {
        val built = (overlay as? Overlay.Built)?.document?.use { document ->
            File(run, "calque-${fiches.size}.pdf").also { FullWriter.write(document, it.outputStream()) {} }
        }
        fiches += fiche(source, page).put("overlay", built?.name ?: JSONObject.NULL)
            .put("result", overlay.javaClass.simpleName)
    }

    /** Le document [page], écrit pour le test [name], et son calque [overlay] : tous deux exportés, puis les fiches récrites. */
    fun writtenCase(name: String, page: File, overlay: File) {
        val case = "$name-${fiches.count { it.getString("test") == name }}"
        page.copyTo(File(run, "$case.pdf"))
        overlay.copyTo(File(run, "$case-calque.pdf"))
        fiches += fiche(case, page = 0).put("test", name).put("written", "$case.pdf").put("overlay", "$case-calque.pdf")
            .put("result", Overlay.Built::class.java.simpleName)
        write()
    }

    fun write() = ProofExport.write(File(run, "fiches.json"), fiches)

    private fun fiche(source: String, page: Int) = JSONObject().put("source", source).put("page", page)
}
