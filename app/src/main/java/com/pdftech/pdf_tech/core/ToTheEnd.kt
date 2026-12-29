package com.pdftech.pdf_tech.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * [work] sur [dispatcher], jusqu'au bout et résultat compris, même si l'appelant est annulé entre-temps.
 *
 * Les deux `withContext` ne se réunissent pas : au retour d'un changement de fil, un appelant annulé perd le résultat déjà
 * obtenu, même si le travail, lui, ne s'annulait pas (D-070, 1).
 */
suspend fun <T> toTheEnd(dispatcher: CoroutineDispatcher, work: suspend () -> T): T =
    withContext(NonCancellable) { withContext(dispatcher) { work() } }
