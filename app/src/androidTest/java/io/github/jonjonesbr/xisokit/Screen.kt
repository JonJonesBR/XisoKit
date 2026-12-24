package io.github.jonjonesbr.xisokit

import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry

/**
 * Lê e toca a tela como um leitor de tela faz, sem a biblioteca de testes do Compose. No emulador do
 * Android 15, essa biblioteca às vezes espera para sempre depois que a tela é recriada (giro ou troca
 * de idioma), mesmo com o app respondendo.
 */
object Screen {

    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    /** O Compose não responde à busca pronta do Android, então percorre a árvore. */
    private fun find(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun rec(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (match(node)) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let(::rec)?.let { return it }
            return null
        }
        return automation.rootInActiveWindow?.let(::rec)
    }

    private fun findText(text: String) = find { it.text?.contains(text) == true }

    fun shows(text: String): Boolean = findText(text) != null

    fun waitFor(what: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 30_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < end) {
                val texts = ArrayList<String>()
                find { node -> node.text?.let { texts.add("$it") }; false }
                "Não apareceu na tela: $what. Ela mostra: $texts"
            }
            closeLauncherWarning()
            Thread.sleep(100)
        }
    }

    /**
     * O lançador do emulador, lento, abre um aviso de que parou de responder em cima da tela testada.
     * Só esse é fechado: se o aviso fosse do XisoKit, o teste tem de falhar.
     */
    private fun closeLauncherWarning() {
        val warning = find { it.text?.contains("isn't responding") == true } ?: return
        if (warning.text.contains("XisoKit")) return
        find { it.text?.toString() == "Wait" }?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun waitForText(text: String) = waitFor(text) { shows(text) }

    /** Rola a tela até o texto aparecer e toca nele. */
    fun tap(text: String) {
        var direction = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        waitFor("$text, para tocar") {
            var node = findText(text)
            if (node == null) {
                val moved = find { it.isScrollable }?.performAction(direction) ?: false
                // No fim da lista, volta: a rolagem pode ter passado do texto.
                if (!moved) direction = if (direction == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                } else {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                }
                Thread.sleep(500)
            }
            while (node != null && !node.isClickable) node = node.parent
            node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
        }
    }

    fun type(text: String) = waitFor("campo de texto") {
        val value = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        find { it.isEditable }?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value) ?: false
    }
}
