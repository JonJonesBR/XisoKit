package io.github.jonjonesbr.xisokit

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry

/**
 * Lê a tela como um leitor de tela lê, sem passar pela biblioteca de testes do Compose. No Android 15
 * do emulador, essa biblioteca às vezes fica esperando para sempre depois que a tela é recriada
 * (giro ou troca de idioma), mesmo com o app respondendo.
 */
object Screen {

    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    /** O Compose não responde à busca pronta do Android, então percorre a árvore. */
    fun shows(text: String): Boolean = automation.rootInActiveWindow?.let { contains(it, text) } ?: false

    private fun contains(node: AccessibilityNodeInfo, text: String): Boolean {
        if (node.text?.contains(text) == true) return true
        for (i in 0 until node.childCount) if (node.getChild(i)?.let { contains(it, text) } == true) return true
        return false
    }

    fun waitFor(what: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 30_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < end) { "Não apareceu na tela: $what. Ela mostra: ${texts()}" }
            Thread.sleep(100)
        }
    }

    private fun texts(): List<String> {
        val out = ArrayList<String>()
        fun rec(node: AccessibilityNodeInfo) {
            node.text?.let { out.add(it.toString()) }
            for (i in 0 until node.childCount) node.getChild(i)?.let(::rec)
        }
        automation.rootInActiveWindow?.let(::rec)
        return out
    }

    fun waitForText(text: String) = waitFor(text) { shows(text) }
}
