package com.pdftech.pdf_tech.engine.client

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.os.Process
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Le temps qu'Android met à retirer de ses comptes un processus tué : quelques dizaines de millisecondes d'ordinaire. */
private const val DEATH_MILLIS = 2_000L
private const val POLL_MILLIS = 10L

/**
 * Arrête le processus de [service] s'il vit encore d'une vie précédente de l'appli, et attend qu'Android l'ait vu mort :
 * lié avant, il servirait un binder mourant ([EngineProcess]). Faux s'il ne l'a pas vu mort dans les temps ; le premier
 * lien dira alors ce qu'il en est, et le suivant repartira d'un processus neuf. Avant toute tâche de cette vie-ci
 * seulement : rien ne distingue son processus de celui d'avant.
 */
internal suspend fun stopOrphan(context: Context, service: ComponentName): Boolean {
    val name = context.packageManager.getServiceInfo(service, 0).processName
    val orphan = pidOf(context, name) ?: return true
    Process.killProcess(orphan)
    return withTimeoutOrNull(DEATH_MILLIS) {
        while (pidOf(context, name) == orphan) delay(POLL_MILLIS)
        true
    } ?: false
}

/** Les processus que rend [ActivityManager] sont ceux de l'appli seulement, depuis Android 5.1. */
private fun pidOf(context: Context, processName: String): Int? = context.getSystemService(ActivityManager::class.java)
    .runningAppProcesses
    ?.firstOrNull { it.processName == processName }
    ?.pid
