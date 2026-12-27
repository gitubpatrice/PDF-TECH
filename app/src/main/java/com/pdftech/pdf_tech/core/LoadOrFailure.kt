package com.pdftech.pdf_tech.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Ce que rend [block], ou l'exception qui l'a arrêté : la seule façon, côté appli, d'en faire une valeur (R-22). L'annulation
 * de la coroutine, elle, passe toujours : l'avaler laisserait courir un travail que l'écran a quitté.
 *
 * Large exprès : un fournisseur de documents, une autre appli, peut renvoyer presque toute exception d'exécution.
 */
@Suppress("TooGenericExceptionCaught")
suspend fun <T> loadOrFailure(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: Exception) {
    currentCoroutineContext().ensureActive()
    Result.failure(e)
}
