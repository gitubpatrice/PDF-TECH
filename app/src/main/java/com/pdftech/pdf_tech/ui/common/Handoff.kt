package com.pdftech.pdf_tech.ui.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import com.pdftech.pdf_tech.data.outputs.PublishedFile

/** Le type des documents que l'appli reçoit et rend. */
const val PDF_TYPE = "application/pdf"

/** Ouvre [file] dans l'appli que l'utilisateur préfère, en lecture ; faux si aucune ne sait. */
fun Context.openElsewhere(file: PublishedFile): Boolean = try {
    startActivity(
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(file.uri, PDF_TYPE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
    )
    true
} catch (expected: ActivityNotFoundException) {
    false
}

/** Propose d'envoyer [file] à une autre appli, qui ne reçoit que le droit de le lire. */
fun Context.share(file: PublishedFile) {
    val send = Intent(Intent.ACTION_SEND)
        .setType(PDF_TYPE)
        .putExtra(Intent.EXTRA_STREAM, file.uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    startActivity(Intent.createChooser(send, null))
}
