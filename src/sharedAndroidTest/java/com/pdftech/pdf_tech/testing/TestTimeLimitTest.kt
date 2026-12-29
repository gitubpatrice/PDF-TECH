package com.pdftech.pdf_tech.testing

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.notification.RunListener
import java.util.ServiceLoader

/** Un service oublié à la construction ne se dirait que le jour d'un blocage, par une heure perdue. */
class TestTimeLimitTest {
    @Test
    fun theRunnerFindsTheTimeLimit() {
        assertThat(ServiceLoader.load(RunListener::class.java).map { it.javaClass }).contains(TestTimeLimit::class.java)
    }
}
