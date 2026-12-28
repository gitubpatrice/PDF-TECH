package com.pdftech.pdf_tech.engine.client

import android.content.ComponentName
import android.content.Context
import android.os.Process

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
    return awaitDeath(context, orphan)
}

private fun pidOf(context: Context, processName: String): Int? =
    processesOf(context).firstOrNull { it.processName == processName }?.pid
