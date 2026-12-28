package com.pdftech.pdf_tech.ui.common

import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import java.util.WeakHashMap

/**
 * Tant que ceci est à l'écran, un mot de passe s'y tape (D-063, F4) : ni capture, ni enregistrement, une vignette vide
 * parmi les applis récentes (`FLAG_SECURE`), et rien n'est offert au remplissage automatique, ni à remplir ni à garder.
 * Repris de Read Files Tech (`ui/common/SecureWindow.kt` et `ui/vault/VaultFields.kt`, commit 3f474a8, D-016).
 */
@Composable
internal fun SecureWindow() {
    val view = LocalView.current
    DisposableEffect(view) {
        val before = view.importantForAutofill
        view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        onDispose { view.importantForAutofill = before }
    }
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        SecureWindows.acquire(window)
        onDispose { SecureWindows.release(window) }
    }
}

/**
 * Le drapeau, COMPTÉ par fenêtre : deux écrans protégés à la fois, l'un glissant sur l'autre, le gardent jusqu'au départ
 * du second. Sur le fil principal seulement, comme les compositions.
 */
private object SecureWindows {
    private val counts = WeakHashMap<Window, Int>()

    fun acquire(window: Window) {
        val count = (counts[window] ?: 0) + 1
        counts[window] = count
        if (count == 1) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    fun release(window: Window) {
        val count = (counts[window] ?: return) - 1
        if (count > 0) {
            counts[window] = count
        } else {
            counts.remove(window)
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}
