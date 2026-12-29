package com.pdftech.pdf_tech.ui.home

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.SdkSuppress
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.TruthJUnit.assume
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.browse.FullAccess
import com.pdftech.pdf_tech.data.browse.Place
import com.pdftech.pdf_tech.data.browse.StorageAccess
import com.pdftech.pdf_tech.data.settings.SettingsStore
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.TestStore
import com.pdftech.pdf_tech.testing.giveBackAllAccess
import com.pdftech.pdf_tech.testing.newRecents
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * L'accès à tous les fichiers, tel que l'accueil le suit (D-069, 4 et 5). La permission d'Android est jouée : la retirer pour de
 * vrai tuerait le test.
 */
class StorageViewModelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val documents = FickleDocuments(context.contentResolver)
    private val store = TestStore(context)
    private val settings = SettingsStore(store.data, store.scope)
    private var isPermitted = false
    private val access = StorageAccess(context, settings, permitted = { isPermitted })
    private val model = StorageViewModel(access, settings, newRecents(context, store))

    @Before
    fun prepare() = documents.clear()

    @After
    fun clean() {
        documents.clear()
        giveBackAllAccess(context)
        store.close()
    }

    @Test
    fun itTurnsOnOnlyIfAndroidGrantsIt() {
        assumeItExists()

        model.answered()
        assertThat(said()).isEqualTo(uiText(R.string.full_refused))
        assertThat(isKept()).isFalse()

        isPermitted = true
        model.answered()
        awaitAccess(FullAccess.On)
        assertThat(isKept()).isTrue()

        model.turnOff()
        awaitAccess(FullAccess.Off)
        assertThat(isKept()).isFalse()
    }

    /** Retiré dans les réglages d'Android, il se dit une fois, puis ne se redemande plus. */
    @Test
    fun aWithdrawnAccessIsSaidOnce_andTurnsOff() {
        assumeItExists()
        isPermitted = true
        model.answered()
        awaitAccess(FullAccess.On)

        isPermitted = false
        model.check()
        assertThat(said()).isEqualTo(uiText(R.string.full_withdrawn))
        assertThat(isKept()).isFalse()

        isPermitted = true
        model.check()
        awaitAccess(FullAccess.Off)
        assertThat(model.message.value).isNull()
    }

    /** L'interrupteur qui ne bouge pas sans un mot passerait pour une panne de l'appli (D-071, 2). */
    @Test
    fun aSettingTheDiskRefusesIsSaid_andNothingChanges() {
        assumeItExists()
        isPermitted = true
        store.refusesWrites = true

        model.answered()

        assertThat(said()).isEqualTo(uiText(R.string.setting_not_written))
        assertThat(model.fullAccess.value).isEqualTo(FullAccess.Off)
        assertThat(isKept()).isFalse()
    }

    /** Proposer d'allumer un accès déjà allumé n'aiderait personne : l'explorateur mène où le sélecteur refuse d'aller (D-071, 4). */
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.R)
    fun whatThePickerRefusesIsReachedAnotherWay() {
        model.nothingChosen()
        assertThat(said()).isEqualTo(uiText(R.string.files_folder_limits))

        isPermitted = true
        model.answered()
        awaitAccess(FullAccess.On)

        model.nothingChosen()
        assertThat(said()).isEqualTo(uiText(R.string.files_folder_limits_browse))
    }

    @Test
    fun aChosenFolderIsKept() {
        documents.document("a.pdf")

        val place = model.choose(documents.grantTree())

        assertThat(place).isEqualTo(Place.Tree.chosen(documents.tree))
        val kept = runBlocking { withTimeout(WAIT_MILLIS) { model.folder.filterNotNull().first() } }
        assertThat(kept.name).isEqualTo("racine")
        assertThat(Place.Tree(kept.ref.uri)).isEqualTo(place)
    }

    private fun assumeItExists() = assume().that(Build.VERSION.SDK_INT).isNotEqualTo(Build.VERSION_CODES.Q)

    private fun isKept(): Boolean = runBlocking {
        settings.awaitWritten()
        checkNotNull(settings.settings.value).fullStorage
    }

    private fun awaitAccess(expected: FullAccess) = runBlocking {
        withTimeout(WAIT_MILLIS) { model.fullAccess.first { it == expected } }
    }

    /** Ce qui vient d'être dit, et qui est lu. */
    private fun said(): UiText = runBlocking {
        withTimeout(WAIT_MILLIS) { model.message.filterNotNull().first() }.also { model.messageRead() }
    }

    private companion object {
        const val WAIT_MILLIS = 10_000L
    }
}
