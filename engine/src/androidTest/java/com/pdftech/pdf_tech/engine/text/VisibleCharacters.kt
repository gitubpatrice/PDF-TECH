package com.pdftech.pdf_tech.engine.text

import java.text.Normalizer

/** [text], ses ligatures dépliées et ses blancs retirés : la forme où le moteur et PDFium s'accordent. */
internal fun visibleCharacters(text: String): List<Char> =
    Normalizer.normalize(text, Normalizer.Form.NFKC).filterNot(Char::isWhitespace).toList()
