package com.pdftech.pdf_tech.engine.measure

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.service.OracleCase
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Ce que les tests font du service des mesures (D-061, E3) : une mesure dans un processus `:measure` neuf, attendue
 * jusqu'à ce que ce processus soit mort, puis sa fiche relue.
 */
internal object Measures {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    /** Les mesures ne tournent que sur demande, `-e mesures 1` : jamais en CI ni dans la suite ordinaire. */
    fun assumeAsked() = assumeTrue(
        "mesures non demandées (-e $ARGUMENT 1)",
        InstrumentationRegistry.getArguments().getString(ARGUMENT) == "1",
    )

    /**
     * Les cas de [cases] dont le nom contient le texte de `-e cas <texte>`, tous sans lui : une mesure se rejoue sur un
     * document. Un texte qui n'en garde aucun est une faute de frappe, pas un passage vide.
     */
    fun selected(cases: List<OracleCase>): List<OracleCase> {
        val text = InstrumentationRegistry.getArguments().getString(CASE_ARGUMENT) ?: return cases
        val kept = cases.filter { text in it.id }
        assertWithMessage("aucun cas ne contient « $text »").that(kept).isNotEmpty()
        return kept
    }

    /**
     * Jamais dans un APK debuggable : ART l'interprète et CheckJNI vérifie chaque appel natif, ses durées ne sont pas
     * celles de l'appli (D-061, E2, point 10).
     */
    fun requireNotDebuggable() =
        assertWithMessage("APK de test debuggable : le construire avec -Ppdftech.mesures=true")
            .that(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE).isEqualTo(0)

    /**
     * Ce qui fait les durées, noté une fois par passage dans [run] (`appareil.json`) : les propriétés du système et
     * l'état de compilation de l'APK, lus par le shell comme `adb` les lirait (D-061, E3, point 1).
     */
    fun describeDevice(run: File) {
        val device = JSONObject()
        PROPERTIES.forEach { device.put(it, shell("getprop $it").trim()) }
        val compilation = shell("dumpsys package ${context.packageName}").lines().map(String::trim)
            .filter { "[status=" in it || "compilation_filter" in it }
        device.put(COMPILATION, JSONArray(compilation))
        run.mkdirs()
        File(run, DEVICE_FILE).writeText(device.toString(1))
    }

    private fun shell(command: String): String {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes().decodeToString() }
    }

    /** [request] mesurée dans un `:measure` neuf, attendu mort ensuite ; sa fiche. */
    fun measure(request: MeasureRequest): JSONObject {
        val replied = CountDownLatch(1)
        val died = CountDownLatch(1)
        val replies = Messenger(
            Handler(Looper.getMainLooper()) {
                replied.countDown()
                true
            },
        )
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                service.linkToDeath({ died.countDown() }, 0)
                val message = Message.obtain()
                message.data = request.toBundle()
                message.replyTo = replies
                Messenger(service).send(message)
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        check(context.bindService(Intent(context, MeasureService::class.java), connection, Context.BIND_AUTO_CREATE)) {
            "service des mesures introuvable"
        }
        try {
            check(replied.await(MEASURE_MINUTES, TimeUnit.MINUTES)) { "aucune réponse pour ${request.case.id}" }
        } finally {
            context.unbindService(connection)
        }
        check(died.await(DEATH_SECONDS, TimeUnit.SECONDS)) { "le processus des mesures survit à sa mesure" }
        check(request.fiche.isFile) { "aucune fiche pour ${request.case.id}" }
        return JSONObject(request.fiche.readText())
    }

    private const val ARGUMENT = "mesures"
    private const val CASE_ARGUMENT = "cas"
    private const val DEVICE_FILE = "appareil.json"
    private const val COMPILATION = "compilation"
    private val PROPERTIES = listOf(
        "ro.build.type",
        "ro.debuggable",
        "dalvik.vm.checkjni",
        "ro.kernel.android.checkjni",
        "dalvik.vm.heapgrowthlimit",
        "dalvik.vm.heapsize",
        "pm.dexopt.install",
    )
    private const val MEASURE_MINUTES = 15L
    private const val DEATH_SECONDS = 30L
}
