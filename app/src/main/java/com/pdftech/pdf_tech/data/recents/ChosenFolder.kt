package com.pdftech.pdf_tech.data.recents

import com.pdftech.pdf_tech.data.files.DocumentRef

/** Le dernier dossier que l'utilisateur a confié à l'appli ; [name] est nul si son fournisseur n'en donne pas. */
data class ChosenFolder(val ref: DocumentRef.Provider, val name: String?)
