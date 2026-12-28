package com.pdftech.pdf_tech.testing

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.pdftech.pdf_tech.PdfTechApplication
import com.pdftech.pdf_tech.data.legacy.FlutterStorageFormat
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.security.KeyStore

/**
 * Le stockage chiffré de la 1.x, écrit par la bibliothèque même que son plugin employait : androidx security-crypto
 * 1.1.0-alpha06, appelée comme `FlutterSecureStorage.java:238-255` de flutter_secure_storage 9.2.4. Tink est ici celui de
 * l'appli ; une vraie 1.13.7, avec le sien, est relue par l'essai sur appareil (D-065, F3).
 *
 * Attend d'abord que l'appli qui porte les tests ait fini sa propre reprise : son ménage emporterait ce qu'un test pose ici.
 */
class FlutterSandbox(private val context: Context) {
    val file = File(context.dataDir, "shared_prefs/${FlutterStorageFormat.FILE}.xml")
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val hasMasterKey: Boolean get() = keyStore.containsAlias(FlutterStorageFormat.MASTER_KEY)

    init {
        runBlocking { withTimeout(OWN_STARTUP_MILLIS) { (context as PdfTechApplication).legacyStartup.work?.join() } }
    }

    @Suppress("DEPRECATION") // L'API que le plugin appelait.
    fun write(values: Map<String, String>) {
        val masterKey = MasterKey.Builder(context, FlutterStorageFormat.MASTER_KEY)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        val preferences = EncryptedSharedPreferences.create(
            context,
            FlutterStorageFormat.FILE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
        val editor = preferences.edit()
        values.forEach { (key, value) -> editor.putString(FlutterStorageFormat.KEY_PREFIX + key, value) }
        check(editor.commit()) { "écriture refusée" }
    }

    /** Le fichier tel qu'une mort en pleine écriture le laisse : seulement sa copie d'avant. */
    fun leaveOnlyTheBackup() {
        val written = file.readBytes()
        context.deleteSharedPreferences(FlutterStorageFormat.FILE)
        File("$file.bak").writeBytes(written)
    }

    fun loseMasterKey() = keyStore.deleteEntry(FlutterStorageFormat.MASTER_KEY)

    /** La suppression seule laisserait pleine l'instance que le processus garde. */
    fun clear() {
        context.getSharedPreferences(FlutterStorageFormat.FILE, Context.MODE_PRIVATE).edit().clear().commit()
        context.deleteSharedPreferences(FlutterStorageFormat.FILE)
        loseMasterKey()
    }

    private companion object {
        const val OWN_STARTUP_MILLIS = 15_000L
    }
}
