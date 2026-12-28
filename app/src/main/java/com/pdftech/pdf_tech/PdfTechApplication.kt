package com.pdftech.pdf_tech

import android.app.Application
import com.pdftech.pdf_tech.core.AppProcess
import com.pdftech.pdf_tech.startup.AppStartup
import com.pdftech.pdf_tech.startup.LegacyStartup
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.migration.CustomInject
import dagger.hilt.android.migration.CustomInjection
import javax.inject.Inject

/**
 * L'appli, dans chacun de ses processus. L'injection est demandée ([CustomInject]) au lieu d'être automatique : dans
 * `:pdf`, ni graphe, ni purge (R-02 ; D-063, B1). Purger là effacerait l'espace que le moteur vient de recevoir.
 */
@CustomInject
@HiltAndroidApp
class PdfTechApplication : Application() {
    @Inject
    lateinit var startup: AppStartup

    @Inject
    lateinit var legacyStartup: LegacyStartup

    override fun onCreate() {
        super.onCreate()
        val process = AppProcess.current(this)
        if (process == AppProcess.Worker) return
        CustomInjection.inject(this)
        startup.begin(process)
        legacyStartup.begin(process)
    }
}
