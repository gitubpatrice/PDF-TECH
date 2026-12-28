package com.pdftech.pdf_tech.data.legacy

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.settings.AppSettings
import com.pdftech.pdf_tech.data.settings.ThemeChoice
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class LegacyValuesTest {
    @Test
    fun `the settings are read, and what is missing is the initial one`() {
        val chosen = mapOf("theme_mode" to "dark", "secure_night_mode_pdf" to "true", "full_storage_mode_v1" to "true")

        assertThat(LegacyValues(chosen).settings).isEqualTo(AppSettings(ThemeChoice.Dark, nightReading = true, fullStorage = true))
        assertThat(LegacyValues(emptyMap()).settings).isEqualTo(AppSettings())
        assertThat(LegacyValues(mapOf("theme_mode" to "sepia", "secure_night_mode_pdf" to "1")).settings).isEqualTo(AppSettings())
    }

    @Test
    fun `the recents are read from their double encoding, each with its page`() {
        val values = recents(entry(PICKED, isFavorite = true), entry("/sdcard/Résumé été.pdf")) +
            ("secure_last_page_${dartHashOf(PICKED)}" to "12")

        assertThat(LegacyValues(values).recents).containsExactly(
            LegacyRecent(PICKED, "facture.pdf", OPENED, sizeBytes = 48_213, isFavorite = true, page = 11),
            LegacyRecent("/sdcard/Résumé été.pdf", "facture.pdf", OPENED, sizeBytes = 48_213, isFavorite = false, page = 0),
        ).inOrder()
    }

    @Test
    fun `a page that means nothing is the first one`() {
        for (page in listOf("0", "-3", "douze")) {
            val values = recents(entry(PICKED)) + ("secure_last_page_${dartHashOf(PICKED)}" to page)

            assertThat(LegacyValues(values).recents.single().page).isEqualTo(0)
        }
    }

    @Test
    fun `an invalid entry is ignored, the others stay`() {
        val values = recents(
            entry(""),
            entry("/a.pdf", name = ""),
            entry("/a.pdf", size = -1),
            entry("/a.pdf", opened = "hier"),
            "pas du JSON",
            entry("/ok.pdf"),
        )

        assertThat(LegacyValues(values).recents.map(LegacyRecent::path)).containsExactly("/ok.pdf")
        assertThat(LegacyValues(mapOf("secure_recent_files" to "{pas un tableau")).recents).isEmpty()
    }

    private companion object {
        const val PICKED = "/data/user/0/com.pdftech.pdf_tech/cache/file_picker/1764856931123/facture.pdf"
        val OPENED: LocalDateTime = LocalDateTime.of(2026, 12, 4, 15, 2, 11, 123_456_000)

        fun recents(vararg entries: String) = mapOf("secure_recent_files" to JSONArray(entries.toList()).toString())

        fun entry(
            path: String,
            name: String = "facture.pdf",
            size: Long = 48_213,
            opened: String = "2026-12-04T15:02:11.123456",
            isFavorite: Boolean? = null,
        ): String = JSONObject()
            .put("path", path)
            .put("name", name)
            .put("lastOpened", opened)
            .put("sizeBytes", size)
            .apply { isFavorite?.let { put("isFavorite", it) } }
            .toString()
    }
}
