package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.meansDiskFull
import com.pdftech.pdf_tech.engine.document.meansOutOfMemory
import com.pdftech.pdf_tech.engine.job.InputUnavailableException
import com.pdftech.pdf_tech.engine.job.JobCancelledException

/**
 * Ce que rend [block], ou la fin que dit ce qu'il a levé, remise à [ended]. C'est le premier attrape-tout de la liste
 * fermée de R-22, celui de `PdfBinder.answer()` de Read Files Tech (3f474a8, `PdfService.kt:186-203`), pour une tâche
 * de la voie « outil » ([ToolLane]) comme pour l'ouverture d'une session ([ServedSession]) : quoi qu'un fichier piégé
 * fasse lever aux bibliothèques, la réponse part, et l'appli vit. Ce qui ne se rattrape pas (un plantage natif, une
 * erreur que [endOf] ne nomme pas) arrête `:pdf`, que le client voit mourir.
 */
// TooGenericExceptionCaught : les exceptions des bibliothèques sur un fichier hostile, toutes une issue (R-22).
@Suppress("TooGenericExceptionCaught")
internal fun <T> endingIn(ended: (JobEnd) -> T, block: () -> T): T = try {
    block()
} catch (thrown: Throwable) {
    ended(endOf(thrown) ?: throw thrown)
}

/**
 * La fin que dit [thrown], dans la liste fermée de R-22 ; nulle pour ce qui ne se rattrape pas. [endingIn] l'emploie, et
 * la copie réécrite d'une session, qui range ses fins (D-062, B.5.3, point 4). Le reste est dit par [failureOf].
 */
internal fun endOf(thrown: Throwable): JobEnd? = when (thrown) {
    is JobCancelledException -> JobEnd.Cancelled
    is InputUnavailableException -> JobEnd.Failed(Failure.InputUnavailable(thrown.input, thrown.problem))
    // Le processus va s'arrêter : ce qui n'y a pas commencé finit comme s'il l'était déjà (D-061, E4).
    is ExhaustedEngineException -> JobEnd.Failed(Failure.EngineStopped)
    is OutOfMemoryError -> JobEnd.Failed(Failure.OutOfMemory)
    // Les objets du document, que `COSWriter` ou `WrittenSize` descendent : un fichier mal formé, comme à l'ouverture
    // (`DocumentOpener.orIfMalformed`), jamais une erreur du moteur (D-061, E4).
    is StackOverflowError -> JobEnd.Refused(listOf(Refusal.Unreadable))
    is Exception -> JobEnd.Failed(failureOf(thrown))
    else -> null
}

/**
 * L'échec que dit [thrown] : un tas épuisé sous la forme qu'Android lui donne dans `String.getBytes`
 * ([meansOutOfMemory] ; D-061, E5), qui épuise le moteur comme un `OutOfMemoryError` ; une erreur qui dit le disque
 * plein, où qu'elle soit née (copie, débordement de PdfBox, sortie), l'échec `StorageFull`, que l'utilisateur peut
 * lever (§7) ; sinon une erreur du moteur.
 */
private fun failureOf(thrown: Exception): Failure = when {
    thrown.meansOutOfMemory() -> Failure.OutOfMemory
    thrown.meansDiskFull() -> Failure.StorageFull
    else -> Failure.Internal
}

/**
 * Le processus est épuisé (§3 ; D-061, E4) : ce qui allait y commencer n'a pas commencé. Une tâche de session sur la
 * voie « outil » le lève à son tour ([PriorityTask]), comme la voie finit ses tâches en `EngineStopped` ([ToolLane]).
 */
internal class ExhaustedEngineException : Exception("processus épuisé")
