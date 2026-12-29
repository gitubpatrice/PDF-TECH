package com.pdftech.pdf_tech.ui.navigation

import android.content.Intent
import android.net.Uri
import android.os.BadParcelableException
import android.os.Bundle
import androidx.core.content.IntentCompat

/**
 * L'adresse du document qu'une autre appli nous demande d'ouvrir, ou nous envoie ; nul s'il n'y en a pas. Rien d'autre ne se
 * lit de l'`Intent` reçu (D-068, 1), et rien n'y est sûr : l'activité est exportée, on peut la viser à côté de ses filtres.
 */
internal fun Intent.receivedDocument(): Uri? = when (action) {
    Intent.ACTION_VIEW -> data
    Intent.ACTION_SEND -> sentStream()
    else -> null
}

/** Android copie ce qui s'envoie dans le `ClipData` : il reste, quand les extras portent un objet d'une classe inconnue. */
private fun Intent.sentStream(): Uri? = try {
    IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java)
} catch (expected: BadParcelableException) {
    clipData?.getItemAt(0)?.uri
}

/** Vrai si Android nous rend un `Intent` d'autrefois, parce qu'on revient de la liste des applis récentes. */
internal val Intent.isFromHistory: Boolean get() = flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0

/**
 * L'activité est exportée, et la navigation cherche dans l'`Intent` reçu un écran à ouvrir et ses arguments : elle n'y trouve
 * rien (D-066, A3). Sur place, et avant elle : recréée par une rotation, l'activité reçoit le même `Intent`.
 */
internal fun Intent.forgetContent() {
    data = null
    clipData = null
    replaceExtras(null as Bundle?)
}
