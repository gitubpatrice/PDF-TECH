package com.pdftech.pdf_tech.engine.text

import android.os.Parcel
import com.pdftech.pdf_tech.engine.client.SessionPart
import com.pdftech.pdf_tech.engine.client.TaskPart
import com.pdftech.pdf_tech.engine.contract.PageWord

/**
 * Les mots d'une page en morceaux de [TaskPart.MAX_BYTES] au plus, mesurés comme ils s'écrivent sur le fil. Un mot seul y
 * tient toujours ([WordBreaker.MAX_WORD]).
 */
internal object WordParts {
    fun of(words: List<PageWord>): List<SessionPart> {
        val parts = mutableListOf<SessionPart>()
        val empty = bytesOf(emptyList())
        var part = mutableListOf<PageWord>()
        var bytes = empty
        words.forEach { word ->
            val more = bytesOf(listOf(word)) - empty
            if (part.isNotEmpty() && bytes + more > TaskPart.MAX_BYTES) {
                parts += SessionPart.Words(part)
                part = mutableListOf()
                bytes = empty
            }
            part += word
            bytes += more
        }
        if (part.isNotEmpty()) parts += SessionPart.Words(part)
        return parts
    }

    /** La taille sur le fil d'un morceau de [words]. */
    private fun bytesOf(words: List<PageWord>): Int {
        val parcel = Parcel.obtain()
        try {
            TaskPart(SessionPart.Words(words)).writeToParcel(parcel, 0)
            return parcel.dataSize()
        } finally {
            parcel.recycle()
        }
    }
}
