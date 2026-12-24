package io.github.jonjonesbr.xisokit

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * Idioma escolhido dentro do app. No Android 13 ou mais novo quem cuida disso é o sistema; nos
 * anteriores, o app guarda a escolha e a aplica em cada tela, no serviço e nas mensagens.
 */
object AppLanguage {

    private const val KEY = "idioma"
    private val systemHandlesIt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    private fun prefs(context: Context) = context.getSharedPreferences("ajustes", Context.MODE_PRIVATE)

    /** Vazio volta para o idioma do sistema. */
    fun set(activity: Activity, tag: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.getSystemService(LocaleManager::class.java).applicationLocales =
                if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
        } else {
            prefs(activity).edit().putString(KEY, tag).commit()
            (activity.application as XisoKitApp).applyLanguage()
            activity.recreate()
        }
    }

    /** O contexto no idioma escolhido, ou o próprio contexto quando não há o que mudar. */
    fun wrap(base: Context): Context {
        if (systemHandlesIt) return base
        val tag = prefs(base).getString(KEY, null).orEmpty()
        // Os números também seguem o idioma: 1,5 GB em português, 1.5 GB em inglês.
        if (tag.isEmpty()) {
            Locale.setDefault(Resources.getSystem().configuration.locales[0])
            return base
        }
        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        // Só o idioma: o resto (tema, tamanho da letra) continua acompanhando o aparelho.
        return base.createConfigurationContext(Configuration().apply { setLocales(LocaleList(locale)) })
    }
}
