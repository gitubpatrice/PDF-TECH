package com.pdftech.pdf_tech.data.legacy

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.pdftech.pdf_tech.BuildConfig
import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.loadOrFailure
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.recents.RecentDocument
import com.pdftech.pdf_tech.data.recents.RecentsEntry
import com.pdftech.pdf_tech.data.recents.completedBy
import com.pdftech.pdf_tech.data.settings.SettingsEntries
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** Ce qu'a donné la reprise. [code] est écrit dans les données de l'utilisateur : il ne change plus. */
internal enum class TakeoverOutcome(val code: String) {
    /** La 1.x n'a rien laissé : une première installation. */
    Nothing("nothing"),
    Whole("whole"),

    /** Une entrée au moins ne se lisait pas ; tout le reste est repris. */
    Partial("partial"),
}

/**
 * La reprise des réglages et des récents de la 1.x (D-065, B), une fois pour toutes : son issue notée, elle ne se refait pas.
 *
 * Un échec ne note rien : le Keystore, le disque peuvent se remettre, l'essai se refait au lancement suivant. Un essai dont
 * rien ne revient (Keystore muet, mort de l'appli) a été compté avant de commencer : après [MAX_BEGUN], il n'y en a plus
 * avant la version suivante de l'appli, qui l'aura peut-être corrigé.
 */
@Singleton
class LegacyTakeover internal constructor(
    private val data: DataStore<Preferences>,
    private val copies: LegacyCopies,
    private val read: () -> FlutterValues?,
    private val io: CoroutineDispatcher,
    private val appVersion: Int,
    private val recentsEntry: RecentsEntry = RecentsEntry(),
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        data: DataStore<Preferences>,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(data, LegacyCopies(context), FlutterStorage(context)::read, io, BuildConfig.VERSION_CODE)

    /** Met à l'abri les copies que l'utilisateur a peut-être modifiées. À part de [run] : aucune des deux n'attend l'autre. */
    suspend fun shelterModifiedCopies() = withContext(io) { copies.shelterModified() }

    /**
     * Reprend ce qui peut l'être, si ce n'est pas déjà fait. Vrai si plus rien n'est à reprendre, aujourd'hui ou depuis un
     * autre jour : les restes peuvent alors partir. Lève si rien n'a pu être repris cette fois.
     */
    suspend fun run(): Boolean = withContext(io) {
        if (OUTCOME !in data.data.first() && begin()) {
            val attempt = loadOrFailure { take() }
            // Revenu, bien ou mal : ce n'est pas un essai perdu.
            data.edit { it -= BEGUN }
            attempt.getOrThrow()
        }
        data.data.first()[OUTCOME] in setOf(TakeoverOutcome.Nothing.code, TakeoverOutcome.Whole.code)
    }

    /** Compte un essai de plus pour cette version. Faux si trop d'entre eux ne sont pas revenus. */
    private suspend fun begin(): Boolean {
        val after = data.edit { preferences ->
            val begun = if (preferences[BEGUN_BY] == appVersion) preferences[BEGUN] ?: 0 else 0
            preferences[BEGUN_BY] = appVersion
            preferences[BEGUN] = begun + 1
        }
        return checkNotNull(after[BEGUN]) <= MAX_BEGUN
    }

    /** Les copies d'abord, les données ensuite, d'un seul coup avec l'issue : coupé n'importe où, l'essai se reprend. */
    private suspend fun take() {
        val values = read()
        val legacy = LegacyValues(values?.texts.orEmpty())
        val recents = legacy.recents.map(::located)
        copies.settle()
        data.edit { preferences ->
            if (values != null) {
                SettingsEntries.complete(preferences, legacy.settings)
                recentsEntry.put(preferences, recentsEntry.of(preferences).completedBy(recents))
            }
            preferences[OUTCOME] = outcomeOf(values).code
        }
    }

    private fun outcomeOf(values: FlutterValues?): TakeoverOutcome = when {
        values == null -> TakeoverOutcome.Nothing
        values.isWhole -> TakeoverOutcome.Whole
        else -> TakeoverOutcome.Partial
    }

    private fun located(recent: LegacyRecent) = RecentDocument(
        ref = DocumentRef.Local(copies.locate(recent.path)),
        info = DocumentInfo(recent.name, recent.sizeBytes),
        openedAt = recent.openedAt.atZone(ZoneId.systemDefault()).toInstant(),
        isFavorite = recent.isFavorite,
        page = recent.page,
    )

    internal companion object {
        val OUTCOME = stringPreferencesKey("takeover")
        const val MAX_BEGUN = 3
        private val BEGUN = intPreferencesKey("takeover_begun")
        private val BEGUN_BY = intPreferencesKey("takeover_begun_by")
    }
}
