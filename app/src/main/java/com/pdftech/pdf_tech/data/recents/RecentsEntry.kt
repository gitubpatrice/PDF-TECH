package com.pdftech.pdf_tech.data.recents

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant

/** Où sont les récents, et le dernier dossier confié, dans les données de l'appli : chacun chiffré d'un bloc par [cipher]. */
internal class RecentsEntry(private val cipher: RecentsCipher = RecentsCipher()) {
    /** Vide aussi si plus rien ne peut les relire. Lève si le Keystore ne répond pas : qui écrit doit alors renoncer. */
    fun of(preferences: Preferences): List<RecentDocument> {
        val array = JSONArray(read(preferences, RECENTS) ?: return emptyList())
        return (0 until array.length()).mapNotNull { index -> array.optJSONObject(index)?.let(::parse) }
    }

    /** Écrit [recents]. Lève si le Keystore ne répond pas. */
    fun put(preferences: MutablePreferences, recents: List<RecentDocument>) {
        val array = JSONArray(recents.map(::json))
        write(preferences, RECENTS, array.toString())
    }

    /** Nul aussi si plus rien ne peut le relire. Lève si le Keystore ne répond pas. */
    fun folderOf(preferences: Preferences): ChosenFolder? {
        val json = JSONObject(read(preferences, FOLDER) ?: return null)
        return ChosenFolder(DocumentRef.Provider(json.getString(URI)), if (json.has(NAME)) json.getString(NAME) else null)
    }

    /** Écrit [folder]. Lève si le Keystore ne répond pas. */
    fun putFolder(preferences: MutablePreferences, folder: ChosenFolder) =
        write(preferences, FOLDER, JSONObject().put(URI, folder.ref.uri).put(NAME, folder.name).toString())

    /** Tout ce dont la permission se garde. Lève si le Keystore ne répond pas. */
    fun refsIn(preferences: Preferences): List<DocumentRef> =
        of(preferences).map(RecentDocument::ref) + listOfNotNull(folderOf(preferences)?.ref)

    private fun read(preferences: Preferences, key: Preferences.Key<ByteArray>): String? =
        preferences[key]?.let { cipher.open(it, purpose = key.name) }?.let(::String)

    private fun write(preferences: MutablePreferences, key: Preferences.Key<ByteArray>, text: String) {
        preferences[key] = cipher.seal(text.toByteArray(), purpose = key.name)
    }

    private fun json(recent: RecentDocument) = JSONObject()
        .put(NAME, recent.info.name)
        .put(SIZE, recent.info.size)
        .put(OPENED, recent.openedAt.toEpochMilli())
        .put(FAVORITE, recent.isFavorite)
        .put(PAGE, recent.page)
        .apply {
            when (val ref = recent.ref) {
                is DocumentRef.Provider -> put(URI, ref.uri)
                is DocumentRef.Local -> put(PATH, ref.path)
            }
        }

    /** Une entrée qu'une autre version aurait écrite autrement ne coûte qu'elle-même. */
    private fun parse(json: JSONObject): RecentDocument? = try {
        RecentDocument(
            ref = if (json.has(URI)) DocumentRef.Provider(json.getString(URI)) else DocumentRef.Local(json.getString(PATH)),
            // Absents si personne ne les a dits.
            info = DocumentInfo(
                name = if (json.has(NAME)) json.getString(NAME) else null,
                size = if (json.has(SIZE)) json.getLong(SIZE) else null,
            ),
            openedAt = Instant.ofEpochMilli(json.getLong(OPENED)),
            isFavorite = json.getBoolean(FAVORITE),
            page = json.getInt(PAGE),
        )
    } catch (expected: JSONException) {
        null
    }

    private companion object {
        val RECENTS = byteArrayPreferencesKey("recents")
        val FOLDER = byteArrayPreferencesKey("folder")
        const val URI = "uri"
        const val PATH = "path"
        const val NAME = "name"
        const val SIZE = "size"
        const val OPENED = "opened"
        const val FAVORITE = "favorite"
        const val PAGE = "page"
    }
}
