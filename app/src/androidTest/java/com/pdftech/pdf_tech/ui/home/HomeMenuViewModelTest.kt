package com.pdftech.pdf_tech.ui.home

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.settings.SettingsStore
import com.pdftech.pdf_tech.data.settings.ThemeChoice
import com.pdftech.pdf_tech.testing.TestStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test

/** Le thème choisi dans le menu, sur un disque plein. */
class HomeMenuViewModelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = TestStore(context)
    private val settings = SettingsStore(store.data, store.scope)
    private val model = HomeMenuViewModel(settings)

    @After
    fun clean() = store.close()

    /** Le choix ne bouge pas : la fenêtre dit pourquoi, jusqu'au choix qui s'écrit (D-071, 2). */
    @Test
    fun aThemeTheDiskRefusesIsSaid_untilOneIsWritten() {
        store.refusesWrites = true
        choose(ThemeChoice.Dark)
        awaitRefusal(true)

        store.refusesWrites = false
        choose(ThemeChoice.Light)
        awaitRefusal(false)
        runBlocking { settings.awaitWritten() }
        assertThat(model.settings.value?.theme).isEqualTo(ThemeChoice.Light)
    }

    private fun choose(theme: ThemeChoice) =
        InstrumentationRegistry.getInstrumentation().runOnMainSync { model.choose(theme) }

    private fun awaitRefusal(expected: Boolean) = runBlocking {
        withTimeout(WAIT_MILLIS) { model.isRefused.first { it == expected } }
    }

    private companion object {
        const val WAIT_MILLIS = 10_000L
    }
}
