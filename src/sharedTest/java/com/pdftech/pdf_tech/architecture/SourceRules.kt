package com.pdftech.pdf_tech.architecture

/** `catch` d'un type si large qu'il prend aussi l'annulation, ou de l'annulation elle-même (R-22). */
private val WIDE_CATCH = Regex(
    """catch\s*\(\s*\w+\s*:\s*(\w+\.)*(CancellationException|IllegalStateException|RuntimeException|Exception|Throwable|Error)\s*\)""",
)

private val FALLBACK = Regex("""\belse\s*->""")

/** Par fichier qui en a, le nombre de `catch` larges. */
fun Map<String, KotlinSource>.wideCatches(): Map<String, Int> =
    mapValues { (_, source) -> WIDE_CATCH.findAll(source.code).count() }.filterValues { it > 0 }

/** Les branches `else ->` d'un `when` (R-07, R-23) : un cas de plus y passerait sans rien faire échouer. */
fun KotlinSource.fallbacks(): Int = FALLBACK.findAll(code).count()
