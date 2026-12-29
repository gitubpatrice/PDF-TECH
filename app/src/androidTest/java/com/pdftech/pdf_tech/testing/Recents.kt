package com.pdftech.pdf_tech.testing

import android.content.Context
import com.pdftech.pdf_tech.data.files.DocumentAccess
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.DocumentStates
import com.pdftech.pdf_tech.data.files.Documents
import com.pdftech.pdf_tech.data.recents.RecentDocument
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import com.pdftech.pdf_tech.data.recents.RecentsCipher
import com.pdftech.pdf_tech.data.recents.RecentsEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

private const val NOTED_MILLIS = 10_000L

/** Les récents d'une vie neuve de l'appli, gardés dans [store]. */
internal fun newRecents(
    context: Context,
    store: TestStore,
    cipher: RecentsCipher = RecentsCipher(),
    access: DocumentAccess = DocumentAccess(context),
): RecentDocuments {
    val states = DocumentStates(context, access, Documents(context, Dispatchers.IO), Dispatchers.IO)
    return RecentDocuments(store.data, RecentsEntry(cipher), access, states, Dispatchers.IO, store.scope)
}

/** Ouvre [ref], et rend [recents] une fois qu'il y est : son entrée n'attend personne. */
internal fun recentsShown(recents: RecentDocuments, ref: DocumentRef): List<RecentDocument> = runBlocking {
    recents.add(ref)
    withTimeout(NOTED_MILLIS) { recents.documents.filterNotNull().first { listed -> listed.any { it.ref == ref } } }
}
