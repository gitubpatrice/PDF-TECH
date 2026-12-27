package com.pdftech.pdf_tech.core

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** Le processus dit par son nom (D-063, B4 bis) : jamais un ouvrier pris pour le principal, ni l'inverse. */
class AppProcessTest {
    @Test
    fun `the package's own name is the main process, a suffix is a worker`() {
        assertThat(AppProcess.named(PACKAGE, PACKAGE)).isEqualTo(AppProcess.Main)
        assertThat(AppProcess.named("$PACKAGE:pdf", PACKAGE)).isEqualTo(AppProcess.Worker)
    }

    @Test
    fun `a name that cannot be read is neither`() {
        assertThat(AppProcess.named(null, PACKAGE)).isEqualTo(AppProcess.Unknown)
    }

    private companion object {
        const val PACKAGE = "com.pdftech.pdf_tech.next"
    }
}
