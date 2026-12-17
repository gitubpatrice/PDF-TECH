package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.pdftech.pdf_tech.engine.client.IInputSource
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.job.InputUnavailableException
import java.io.IOException

// Ce que le service demande à l'appli, et lui envoie, pour une tâche ([RunningJob]) comme pour une session
// ([ServedSession]).

/**
 * [input], que l'appli ouvre à cet instant par sa source (§3). Le descripteur est à l'appelant, qui le ferme.
 *
 * @throws InputUnavailableException l'appli ne l'a pas ouverte, ou ne répond plus.
 */
internal fun IInputSource.openInput(input: InputRef): ParcelFileDescriptor {
    val reply = try {
        open(input.index)
    } catch (expected: RemoteException) {
        // L'appli morte, sa surveillance (`linkToDeath`) arrête ce qui l'attendait ; vivante, l'entrée ne lui est pas
        // parvenue.
        throw InputUnavailableException(input, InputProblem.OPEN_FAILED)
    }
    return when (val opening = checkNotNull(reply) { "entrée ${input.index} sans réponse" }.opening) {
        is InputOpening.Opened -> opening.descriptor
        is InputOpening.Unavailable -> throw InputUnavailableException(input, opening.problem)
    }
}

/**
 * Un envoi à l'appli, qui ne lève pas ; faux s'il a échoué. Qu'il échoue n'arrête rien : l'appli morte, sa surveillance
 * (`linkToDeath`) le fait ; vivante, l'envoi était trop gros pour un appel `oneway`, ce que l'appelant traite.
 */
internal inline fun sent(call: () -> Unit): Boolean = try {
    call()
    true
} catch (expected: RemoteException) {
    false
}

/** Ferme ce descripteur, sans lever : une fin de tâche ou de session ne lève pas. */
internal fun ParcelFileDescriptor.closeQuietly() {
    try {
        close()
    } catch (expected: IOException) {
        // Déjà fermé, ou fermeture refusée : il n'y a rien d'autre à en faire.
    }
}
