package com.pdftech.pdf_tech.data.browse

import android.database.Cursor

// Un fournisseur peut ne pas rendre une colonne demandée, ou la laisser vide.

internal fun Cursor.text(column: String): String? = indexOf(column)?.let(::getString)

internal fun Cursor.number(column: String): Long? = indexOf(column)?.let(::getLong)

private fun Cursor.indexOf(column: String): Int? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }
