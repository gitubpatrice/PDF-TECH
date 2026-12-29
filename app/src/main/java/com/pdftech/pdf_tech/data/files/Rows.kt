package com.pdftech.pdf_tech.data.files

import android.content.Context
import android.database.Cursor
import android.provider.MediaStore

// Un fournisseur peut ne pas rendre une colonne demandée, ou la laisser vide.

internal fun Cursor.text(column: String): String? = indexOf(column)?.let(::getString)

internal fun Cursor.number(column: String): Long? = indexOf(column)?.let(::getLong)

private fun Cursor.indexOf(column: String): Int? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }

/** Vrai si cette ligne de MediaStore est à nous. Depuis Android 10 : avant, il ne retient pas de qui est un fichier. */
internal fun Cursor.isOwnedBy(app: Context): Boolean = text(MediaStore.MediaColumns.OWNER_PACKAGE_NAME) == app.packageName
