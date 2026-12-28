package com.pdftech.pdf_tech.data.legacy

import com.pdftech.pdf_tech.data.settings.AppSettings
import com.pdftech.pdf_tech.data.settings.ThemeChoice
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeParseException

/** Un récent de la 1.x ; le chemin exact est son identité. [openedAt] est une heure locale, sans fuseau. */
internal data class LegacyRecent(
    val path: String,
    val name: String,
    val openedAt: LocalDateTime,
    val sizeBytes: Long,
    val isFavorite: Boolean,

    /** Numérotée à partir de 0 ; la 1.x comptait à partir de 1. */
    val page: Int,
)

/** Ce que disent les valeurs [texts] de la 1.x (inventaire D, §1.2 à §1.4). */
internal class LegacyValues(private val texts: Map<String, String>) {
    val settings = AppSettings(
        theme = ThemeChoice.entries.firstOrNull { it.code == texts["theme_mode"] } ?: ThemeChoice.System,
        nightReading = texts["secure_night_mode_pdf"] == TRUE,
        fullStorage = texts["full_storage_mode_v1"] == TRUE,
    )

    /** Un tableau JSON de chaînes, chacune du JSON à son tour. Une entrée invalide s'ignore, comme dans la 1.x. */
    val recents: List<LegacyRecent> = try {
        val array = JSONArray(texts["secure_recent_files"] ?: "[]")
        (0 until array.length()).mapNotNull { index -> recent(array.optString(index)) }
    } catch (expected: JSONException) {
        emptyList()
    }

    private fun recent(entry: String): LegacyRecent? = try {
        val json = JSONObject(entry)
        LegacyRecent(
            path = json.getString("path"),
            name = json.getString("name"),
            openedAt = LocalDateTime.parse(json.getString("lastOpened")),
            sizeBytes = json.getLong("sizeBytes"),
            isFavorite = json.optBoolean("isFavorite"),
            page = pageOf(json.getString("path")),
        ).takeIf { it.path.isNotEmpty() && it.name.isNotEmpty() && it.sizeBytes >= 0 }
    } catch (expected: JSONException) {
        null
    } catch (expected: DateTimeParseException) {
        null
    }

    private fun pageOf(path: String): Int =
        texts["secure_last_page_${dartHashOf(path)}"]?.toIntOrNull()?.minus(1)?.coerceAtLeast(0) ?: 0

    private companion object {
        const val TRUE = "true"
    }
}
