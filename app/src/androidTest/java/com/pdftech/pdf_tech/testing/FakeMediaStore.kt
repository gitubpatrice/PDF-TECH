package com.pdftech.pdf_tech.testing

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.RequiresApi

/** L'appli, devant un MediaStore qui répond [answer]. */
@RequiresApi(Build.VERSION_CODES.Q)
fun Context.facingMediaStore(answer: () -> Cursor?): Context {
    val provider = object : ContentProvider() {
        override fun onCreate() = true

        override fun query(uri: Uri, columns: Array<String>?, where: String?, values: Array<String>?, order: String?) = answer()

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, where: String?, values: Array<String>?) = 0

        override fun update(uri: Uri, content: ContentValues?, where: String?, values: Array<String>?) = 0
    }
    provider.attachInfo(this, ProviderInfo().apply { authority = MediaStore.AUTHORITY })
    val resolver = ContentResolver.wrap(provider)
    return object : ContextWrapper(this) {
        override fun getContentResolver(): ContentResolver = resolver
    }
}
