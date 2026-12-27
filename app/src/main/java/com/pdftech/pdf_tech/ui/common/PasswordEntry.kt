package com.pdftech.pdf_tech.ui.common

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Passwords

/**
 * Ce que l'utilisateur tape pour répondre à [need]. En mémoire, le temps de l'écran (R-16) : jamais dans un état
 * sauvegardé, que le système écrit sur le disque quand l'appli meurt en arrière-plan.
 */
@Stable
internal class PasswordEntry(val need: PasswordNeed) {
    var opening by mutableStateOf("")
    var user by mutableStateOf("")

    /** Nul tant qu'il en manque un. */
    val passwords: Passwords?
        get() = when {
            opening.isEmpty() -> null
            need != PasswordNeed.BOTH -> Passwords(Password(opening))
            user.isEmpty() -> null
            else -> Passwords(Password(opening), Password(user))
        }
}
