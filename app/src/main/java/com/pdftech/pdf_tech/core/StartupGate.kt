package com.pdftech.pdf_tech.core

import kotlinx.coroutines.CompletableDeferred
import javax.inject.Inject
import javax.inject.Singleton

/**
 * La barrière du démarrage (D-063, B4) : fermée tant que l'appli n'a pas arrêté un `:pdf` orphelin ni purgé ce qu'une mort
 * a laissé. Tout ce qui crée un espace de travail ou publie l'attend : rien de neuf n'est donc purgé. Rien de lent ne se
 * fait devant elle, et elle s'ouvre toujours.
 */
@Singleton
class StartupGate @Inject constructor() {
    private val opened = CompletableDeferred<Unit>()

    suspend fun await() = opened.await()

    fun open() {
        opened.complete(Unit)
    }
}
