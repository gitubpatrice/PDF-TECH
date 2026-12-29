package com.pdftech.pdf_tech.core

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class ToTheEndTest {
    /** Annulé pendant le travail, puis au retour : les deux instants où un résultat se perd. */
    @Test
    fun `a result already there is not thrown away`() {
        var result: String? = null

        runBlocking {
            lateinit var caller: Job
            caller = launch {
                result = toTheEnd(Dispatchers.Default) {
                    caller.cancel()
                    "fini"
                }
            }
        }

        assertThat(result).isEqualTo("fini")
    }
}
