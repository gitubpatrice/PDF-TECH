package com.pdftech.pdf_tech.ui.home

import android.net.Uri

/** Ce que l'utilisateur peut répondre à un document en suspens. */
internal class RescueActions(val restore: () -> Unit, val save: (Uri) -> Unit, val delete: () -> Unit)
