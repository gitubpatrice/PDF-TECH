package com.pdftech.pdf_tech.engine.contract

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Le mot de passe d'un document (R-16) : un type à lui, pour que rien ne l'écrive par mégarde. Son [toString] ne le
 * montre pas ; il n'est ni journalisé ni enregistré, et ne voyage que dans une demande ou l'ouverture d'une session.
 * Pas une `data class` : la sienne écrirait le mot de passe en clair.
 */
@Parcelize
public class Password(internal val text: String) : Parcelable {
    override fun equals(other: Any?): Boolean = other is Password && other.text == text

    override fun hashCode(): Int = text.hashCode()

    override fun toString(): String = "Password(masqué)"
}
