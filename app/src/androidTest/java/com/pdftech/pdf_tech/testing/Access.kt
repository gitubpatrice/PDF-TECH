package com.pdftech.pdf_tech.testing

import android.content.Context
import com.pdftech.pdf_tech.data.files.DocumentAccess
import com.pdftech.pdf_tech.data.outputs.DocumentClaims

/** Les documents que tient une vie neuve de l'appli, sans aucun récent. */
fun newClaims(context: Context) = DocumentClaims(DocumentAccess(context).apply { keep(emptyList()) })

/** Rend à Android toutes les permissions durables, pour le test suivant. */
fun giveBackAllAccess(context: Context) = DocumentAccess(context).run {
    keep(emptyList())
    giveBackForgotten()
}
