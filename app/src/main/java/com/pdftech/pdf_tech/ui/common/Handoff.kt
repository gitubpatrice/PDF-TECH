package com.pdftech.pdf_tech.ui.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.outputs.PublishedFile

/** Le type des documents que l'appli reçoit et rend. */
const val PDF_TYPE = "application/pdf"

/** Ouvre [file] dans l'appli que l'utilisateur préfère, en lecture ; ce qui l'empêche, ou nul. */
fun Context.openElsewhere(file: PublishedFile): UiText? = handOver(
    Intent(Intent.ACTION_VIEW)
        .setDataAndType(file.uri, PDF_TYPE)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
)

/** Propose d'envoyer [file] à une autre appli, qui ne reçoit que le droit de le lire ; ce qui l'empêche, ou nul. */
fun Context.share(file: PublishedFile): UiText? {
    val send = Intent(Intent.ACTION_SEND)
        .setType(PDF_TYPE)
        .putExtra(Intent.EXTRA_STREAM, file.uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return handOver(Intent.createChooser(send, null))
}

private fun Context.handOver(intent: Intent): UiText? = try {
    startActivity(intent)
    null
} catch (expected: ActivityNotFoundException) {
    uiText(R.string.open_no_app)
} catch (expected: SecurityException) {
    // Supprimé depuis par une autre appli, le fichier n'est plus à nous, et ne se prête plus.
    uiText(R.string.open_file_gone)
}
