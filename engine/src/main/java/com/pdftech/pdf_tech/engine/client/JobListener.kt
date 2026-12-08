package com.pdftech.pdf_tech.engine.client

import android.os.Parcel

/**
 * L'écouteur d'une tâche, côté appli : ce que `:pdf` en dit, remis à `onProgress`, puis à `onFinished`.
 *
 * `:pdf` en garde le proxy jusqu'à son prochain ramasse-miettes : la tâche finie, l'écouteur ne retient plus rien de
 * l'appli (la collecte, son écran).
 */
internal class JobListener(
    onProgress: (done: Int, total: Int) -> Unit,
    onFinished: (JobEnd) -> Unit,
) : IJobListener.Stub() {
    private var onProgress: ((done: Int, total: Int) -> Unit)? = onProgress
    private var onFinished: ((JobEnd) -> Unit)? = onFinished

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        callerIsThisApp() && super.onTransact(code, data, reply, flags)

    @Synchronized
    override fun progress(done: Int, total: Int) {
        onProgress?.invoke(done, total)
    }

    @Synchronized
    override fun finished(result: JobResult) {
        onFinished?.invoke(result.end)
        onProgress = null
        onFinished = null
    }

    /**
     * Plus aucune progression ne passe. Elle arrive sur un fil du Binder, la mort de `:pdf` sur un autre : sans ce
     * verrou, une progression en retard suivrait l'issue, qui doit rester le dernier événement (§4).
     */
    @Synchronized
    fun muteProgress() {
        onProgress = null
    }
}
