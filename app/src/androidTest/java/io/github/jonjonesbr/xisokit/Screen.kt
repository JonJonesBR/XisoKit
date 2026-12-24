package io.github.jonjonesbr.xisokit

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry

/**
 * Lê a tela como um leitor de tela lê, sem passar pela biblioteca de testes do Compose. No Android 15
 * do emulador, essa biblioteca às vezes fica esperando para sempre depois que a tela é recriada
 * (giro ou troca de idioma), mesmo com o app respondendo.
 */
object Screen {

    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    fun shows(text: String): Boolean =
        automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text).orEmpty().isNotEmpty()

    fun waitFor(what: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 30_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < end) { "Não apareceu na tela: $what" }
            Thread.sleep(100)
        }
    }

    fun waitForText(text: String) = waitFor(text) { shows(text) }
}
