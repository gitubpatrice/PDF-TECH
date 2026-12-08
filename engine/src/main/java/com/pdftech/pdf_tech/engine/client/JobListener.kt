package com.pdftech.pdf_tech.engine.client

import android.os.Parcel

/**
 * L'écouteur d'une tâche, côté appli : ce que `:pdf` en dit, remis à `onProgress`, puis sa fin, à `onFinished`.
 *
 * Toute fin passe par [end], sous le verrou de la progression : celle que `:pdf` envoie, comme celle que le client
 * constate (`:pdf` arrêté). Elles arrivent sur des fils du Binder différents : la première seule compte, et aucune
 * progression ne la suit, l'issue devant rester le dernier événement (§4).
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

    override fun finished(result: JobResult) = end(result.end)

    /** La tâche est finie ; sans effet si elle l'était déjà. Plus rien ne passe ensuite. */
    @Synchronized
    fun end(end: JobEnd) {
        val finish = onFinished ?: return
        onProgress = null
        onFinished = null
        finish(end)
    }
}
