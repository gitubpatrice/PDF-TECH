package com.pdftech.pdf_tech.core

import android.os.CancellationSignal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * [work], avec un signal qui s'annule avec la coroutine qui l'appelle, à l'instant même et d'où qu'elle s'annule : un
 * fournisseur en ligne peut faire attendre des minutes. Le travail fini, il ne s'annule plus : un fournisseur finit parfois
 * d'envoyer après avoir tout reçu.
 */
suspend fun <T> cancelling(work: suspend (CancellationSignal) -> T): T {
    val caller = currentCoroutineContext()
    val signal = CancellationSignal()
    val relay = CoroutineScope(caller).launch(Dispatchers.Unconfined) {
        try {
            awaitCancellation()
        } finally {
            if (!caller.isActive) signal.cancel()
        }
    }
    return try {
        work(signal)
    } finally {
        relay.cancel()
    }
}
