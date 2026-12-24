package io.github.jonjonesbr.xisokit.storage

import android.content.SharedPreferences
import android.net.Uri

/** Um arquivo ou pasta que o app estava gravando. O access é a URI que veio do seletor, dona da permissão. */
data class Leftover(val uri: Uri, val access: Uri, val name: String, val isFolder: Boolean)

/**
 * Anota o que está sendo gravado, para o app saber na próxima abertura que foi encerrado no meio
 * (bateria, sistema ou "Forçar parada") e oferecer apagar o que ficou incompleto.
 */
class Leftovers(private val prefs: SharedPreferences) {

    fun mark(item: Leftover) {
        // commit, e não apply: a anotação precisa estar no disco antes de a gravação começar.
        prefs.edit()
            .putString(URI, item.uri.toString())
            .putString(ACCESS, item.access.toString())
            .putString(NAME, item.name)
            .putBoolean(FOLDER, item.isFolder)
            .commit()
    }

    fun clear() {
        prefs.edit().clear().commit()
    }

    fun find(): Leftover? {
        val uri = prefs.getString(URI, null) ?: return null
        val access = prefs.getString(ACCESS, null) ?: return null
        return Leftover(Uri.parse(uri), Uri.parse(access), prefs.getString(NAME, null).orEmpty(), prefs.getBoolean(FOLDER, false))
    }

    private companion object {
        const val URI = "uri"
        const val ACCESS = "access"
        const val NAME = "name"
        const val FOLDER = "folder"
    }
}
