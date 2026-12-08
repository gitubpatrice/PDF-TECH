package com.pdftech.pdf_tech.engine.document

import java.io.IOException

/**
 * Le descripteur d'une entrée ne s'est pas lu : support retiré, fournisseur qui ne répond plus. Le fichier n'est pas en
 * cause (§7) : l'appelant en fait une entrée indisponible, jamais un refus du document.
 */
internal class InputReadException(cause: IOException) : IOException(cause)

/**
 * Les lectures du descripteur d'une ouverture, et la première qui a échoué. PdfBox rattrape des `IOException` pour
 * réparer ce qu'il lit, et l'ouverture fait des siennes un refus : retenue ici, l'erreur du descripteur est relevée à
 * la fin de l'ouverture, quoi qu'en aient fait les lecteurs.
 */
internal class ChannelReads {
    var failure: InputReadException? = null
        private set

    /** [read], une lecture du descripteur ; son erreur devient une [InputReadException], retenue. */
    fun <T> of(read: () -> T): T = try {
        read()
    } catch (failed: IOException) {
        val failure = InputReadException(failed)
        if (this.failure == null) this.failure = failure
        throw failure
    }
}
