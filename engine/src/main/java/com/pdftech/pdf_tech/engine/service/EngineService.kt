package com.pdftech.pdf_tech.engine.service

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.write.DiskSpace
import com.pdftech.pdf_tech.engine.write.Workspaces
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

/**
 * Le service du processus `:pdf` (§3, D-060 décision 9) : les outils réels ([Tools]), les espaces de travail de l'appli
 * avec la mémoire principale de la production, les sessions rendues par PdfRenderer, le délai de grâce de la frontière.
 * Son manifeste le tient privé à l'appli.
 *
 * Un binder par instance, comme `PdfService` de Read Files Tech : Android en recrée une à chaque liaison qui suit une
 * déliaison complète. La voie « outil » reste une par processus ([ToolLane]).
 */
internal class EngineService : Service() {
    private val binder by lazy {
        val root = WorkspaceRef.rootIn(this)
        val tools = Tools.ofThisProcess()
        val sessions = SessionRules(PdfRendererOpener, tools.sessionLimits, tools.analysisLimits)
        EngineBinder(tools, Workspaces(root, DiskSpace.of(this)), sessions)
    }

    /** Les ressources de PdfBox-Android (polices, glyphes), que la bibliothèque demande avant tout usage. */
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
    }

    override fun onBind(intent: Intent): IBinder = binder
}
