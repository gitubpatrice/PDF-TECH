package com.pdftech.pdf_tech.ui.common

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.pdftech.pdf_tech.data.files.PDF_TYPE

/** Propose d'ouvrir [document] dans une autre appli, en lecture. Faux si Android refuse d'en prêter le droit. */
fun Context.openElsewhere(document: Uri): Boolean = handOver(Intent(Intent.ACTION_VIEW).setDataAndType(document, PDF_TYPE))

/** Propose d'envoyer [document] à une autre appli, qui ne reçoit que le droit de le lire. Faux si Android refuse d'en prêter le droit. */
fun Context.share(document: Uri): Boolean =
    handOver(Intent(Intent.ACTION_SEND).setType(PDF_TYPE).putExtra(Intent.EXTRA_STREAM, document))

/** Par le sélecteur d'applis, qui dit lui-même quand aucune ne convient, et où nous ne nous proposons pas (D-066, F3). */
private fun Context.handOver(intent: Intent): Boolean = try {
    val ourselves = packageManager.getLaunchIntentForPackage(packageName)?.component
    val chooser = Intent.createChooser(intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)
        .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, listOfNotNull(ourselves).toTypedArray())
    startActivity(chooser)
    true
} catch (expected: SecurityException) {
    false
}
