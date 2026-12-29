package com.pdftech.pdf_tech.testing

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.runner.Description
import org.junit.runner.notification.RunListener
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Aucun test instrumenté ne dure plus de [LIMIT_MINUTES] minutes : au-delà, il échoue avec la pile de tous les fils, et
 * le passage s'arrête là. Sans cette borne, un test figé a coûté soixante minutes de CI sans un mot (28 décembre 2026).
 *
 * Le lanceur le trouve tout seul, déclaré dans `META-INF/services` : aucune commande n'a rien à lui dire. L'option
 * `timeout_msec` du lanceur ne couvre ni `@Before`, ni `@After`, ni les règles, et ne montre que la pile du test, pas
 * celle du fil qu'il attend. Le processus finit : rien n'arrête un fil bloqué dans un appel système, et les tests
 * suivants tourneraient à côté de lui. Les mesures (`-e mesures 1`) durent ce qu'elles durent.
 */
class TestTimeLimit : RunListener() {
    private val watch = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "TestTimeLimit").apply { isDaemon = true }
    }
    private var alarm: ScheduledFuture<*>? = null

    override fun testStarted(description: Description) {
        if (InstrumentationRegistry.getArguments().containsKey("mesures")) return
        alarm = watch.schedule({ stop(description) }, LIMIT_MINUTES, TimeUnit.MINUTES)
    }

    override fun testFinished(description: Description) {
        alarm?.cancel(false)
    }

    private fun stop(description: Description) {
        val stuck = TestStuck("${description.displayName} $STUCK $LIMIT_MINUTES min\n${stacks()}")
        // Le lanceur note l'échec au nom du test en cours ; il ne termine pas le processus lui-même.
        InstrumentationRegistry.getInstrumentation().onException(this, stuck)
        Runtime.getRuntime().halt(1)
    }

    private fun stacks(): String = Thread.getAllStackTraces().entries.joinToString("\n") { (thread, stack) ->
        "« ${thread.name} » (${thread.state})" + stack.joinToString("") { "\n    $it" }
    }.take(MAX_REPORT)

    private class TestStuck(message: String) : Error(message)

    private companion object {
        /** Le plus long, sous un Android 8 lent, dure quarante secondes ; dix-sept dans la CI. */
        const val LIMIT_MINUTES = 5L

        /** `tools/sabotage.py` lit ces mots : un test figé n'y prouve rien. */
        const val STUCK = "ne finit pas en"

        /** Le compte rendu passe par un binder, qui en refuse plus d'un mégaoctet. */
        const val MAX_REPORT = 200_000
    }
}
