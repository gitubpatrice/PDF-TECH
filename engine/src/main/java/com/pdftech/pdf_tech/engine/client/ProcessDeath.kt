package com.pdftech.pdf_tech.engine.client

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.content.Context
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Aucun processus : ce que vaut un pid qu'on n'a pas. */
internal const val NO_PROCESS = 0

/** Le temps qu'Android met à retirer de ses comptes un processus tué : quelques dizaines de millisecondes d'ordinaire. */
private const val DEATH_MILLIS = 2_000L
private const val POLL_MILLIS = 10L

/** Les processus de l'appli, tels qu'Android les compte ; ceux des autres applis ne lui sont pas montrés. */
internal fun processesOf(context: Context): List<RunningAppProcessInfo> =
    context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty()

/**
 * Attend qu'Android ait vu mourir le processus [pid] de l'appli, arrêté juste avant ; faux s'il ne l'a pas vu mort dans
 * les temps. La mort arrive à l'appli par le noyau, parfois avant qu'Android l'ait traitée (vu sur le Galaxy S9) : un
 * service lié dans l'intervalle partirait dans le processus mourant ([EngineProcess]).
 */
internal suspend fun awaitDeath(context: Context, pid: Int): Boolean = withTimeoutOrNull(DEATH_MILLIS) {
    while (processesOf(context).any { it.pid == pid }) delay(POLL_MILLIS)
    true
} ?: false
