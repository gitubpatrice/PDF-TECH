package com.pdftech.pdf_tech.engine.contract

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Les mots de passe d'une demande (R-16 ; D-063, F5). [opening] ouvre le document : nul s'il n'en a pas, ou si
 * l'utilisateur ne l'a pas encore donné. [user], facultatif, est le mot de passe utilisateur, donné à part quand
 * [opening] est celui du propriétaire : un AES-256 ne permet pas de le retrouver, et il faut les deux pour réécrire un
 * document chiffré.
 */
@Parcelize
public data class Passwords(val opening: Password? = null, val user: Password? = null) : Parcelable
