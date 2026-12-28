package com.pdftech.pdf_tech.data.legacy

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.testing.FlutterSandbox
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.security.GeneralSecurityException

/** Le lecteur du stockage de la 1.x, contre la bibliothèque qui l'écrivait (D-065, B1). */
class FlutterStorageTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val sandbox = FlutterSandbox(context)
    private val storage = FlutterStorage(context)

    @Before
    fun prepare() = sandbox.clear()

    @After
    fun clean() = sandbox.clear()

    @Test
    fun everyValueIsRead_andNothingIsRewritten() {
        sandbox.write(VALUES)
        val before = sandbox.file.readBytes()

        val values = checkNotNull(storage.read())

        assertThat(values.texts).containsExactlyEntriesIn(VALUES)
        assertThat(values.isWhole).isTrue()
        assertThat(sandbox.file.readBytes()).isEqualTo(before)
    }

    @Test
    fun withoutTheOldStorage_nothingIsReadNorCreated() {
        assertThat(storage.read()).isNull()

        assertThat(sandbox.file.exists()).isFalse()
        assertThat(sandbox.hasMasterKey).isFalse()
    }

    /** Une mort en pleine écriture ne laisse que la copie d'avant : ce n'est pas « rien ». */
    @Test
    fun theBackupAloneIsRead() {
        sandbox.write(VALUES)
        sandbox.leaveOnlyTheBackup()

        assertThat(checkNotNull(storage.read()).texts).containsExactlyEntriesIn(VALUES)
    }

    /** Une clé absente ressemble à un Keystore en panne : l'échec se dit, et rien ne se perd pour l'essai suivant. */
    @Test
    fun withoutItsMasterKey_itRefuses_andCreatesNone() {
        sandbox.write(VALUES)
        sandbox.loseMasterKey()
        val before = sandbox.file.readBytes()

        assertThrows(GeneralSecurityException::class.java) { storage.read() }

        assertThat(sandbox.file.readBytes()).isEqualTo(before)
        assertThat(sandbox.hasMasterKey).isFalse()
    }

    private companion object {
        val VALUES = mapOf(
            "theme_mode" to "dark",
            "secure_recent_files" to """["{\"path\":\"/sdcard/Download/Relevé été 😀.pdf\",\"name\":\"Relevé été 😀.pdf\"}"]""",
            "secure_last_page_407819635" to "12",
            "vide" to "",
        )
    }
}
