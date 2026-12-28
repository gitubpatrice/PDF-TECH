package com.pdftech.pdf_tech.data.legacy

import com.google.common.truth.Truth.assertThat
import org.json.JSONArray
import org.junit.jupiter.api.Test

class DartStringHashTest {
    /** Calculés par la VM Dart (`tools/dart-vectors` du prototype) : 0 à 300 caractères, accents, émojis, chemins réels. */
    @Test
    fun `every vector of the Dart VM is reproduced`() {
        val vectors = JSONArray(checkNotNull(javaClass.getResource("/dart-string-hash-vectors.json")).readText())
        val wrong = (0 until vectors.length()).map(vectors::getJSONObject)
            .filter { dartHashOf(it.getString("s")) != it.getInt("h") }

        assertThat(vectors.length()).isEqualTo(820)
        assertThat(wrong).isEmpty()
    }

    @Test
    fun `a hash of zero becomes one`() {
        assertThat(dartHashOf("")).isEqualTo(1)
    }
}
