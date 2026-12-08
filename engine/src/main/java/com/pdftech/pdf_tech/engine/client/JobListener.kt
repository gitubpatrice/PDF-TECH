package com.pdftech.pdf_tech.engine.client

import android.os.Parcel

/** L'écouteur d'une tâche, côté appli : ce que `:pdf` en dit, remis à [onProgress], puis à [onFinished]. */
internal class JobListener(
    private val onProgress: (done: Int, total: Int) -> Unit,
    private val onFinished: (JobEnd) -> Unit,
) : IJobListener.Stub() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        callerIsThisApp() && super.onTransact(code, data, reply, flags)

    override fun progress(done: Int, total: Int) = onProgress(done, total)

    override fun finished(result: JobResult) = onFinished(result.end)
}
